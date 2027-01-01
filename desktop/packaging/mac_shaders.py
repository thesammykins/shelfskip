"""Build fragment variants of the bundled MIT compute shaders for Apple's GL 4.1.

Keep the upstream files, notices and coefficients authoritative. Do not apply
this translation to new versions without reviewing their packing and kernels.
"""

import hashlib
import re


def artcnn(source, columns):
    # Store RGBA feature maps in contiguous tiles instead of interleaving
    # them. Adjacent fragments then execute the same output branch. The last
    # convolution adds the first layer's skip connection before applying M4.
    notice, *layers = source.split('//!DESC ')
    parts = [notice]
    for index, layer in enumerate(layers):
        header = re.sub(r'//!COMPUTE .*\n', '', layer.split('#extension')[0])
        if index == 7:
            parts.append('//!DESC ' + header.replace('//!COMPONENTS 4', '//!COMPONENTS 1'))
            parts.append('''vec4 hook() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 features = conv2d_6_mul * texelFetch(conv2d_6_raw, p / 2, 0);
    float y = features[(p.y % 2) * 2 + p.x % 2];
    return vec4(clamp(y, 0.0, 1.0), 0.0, 0.0, 1.0);
}
''')
            continue
        parts.append('//!DESC ' + header)
        bound = re.findall(r'//!BIND (\w+)', header)
        step = f'ivec2({columns}, 2)' if index else 'ivec2(1)'
        size = f'(ivec2({bound[-1]}_size) / {step})'
        fetch = ' + '.join(f'{name}_mul * texelFetch({name}_raw, at, 0)' for name in reversed(bound))
        if not index:
            # For VideoToolbox rectangles mpv's LUMA_size is the reciprocal
            # of a unit texel, not the decoded image extent. Query GL directly.
            parts.append('''ivec2 dimensions(sampler2DRect t) { return textureSize(t); }
ivec2 dimensions(sampler2D t) { return textureSize(t, 0); }
''')
            size = 'dimensions(LUMA_raw)'
            fetch = 'LUMA_tex((vec2(at) + vec2(0.5)) * LUMA_pt)'
        parts.append(f'''vec4 tap(ivec2 p, ivec2 tile) {{
    ivec2 extent = {size};
    if (any(lessThan(p, ivec2(0))) || any(greaterThanEqual(p, extent))) return vec4(0.0);
    ivec2 at = p + tile * extent;
    return {fetch};
}}
vec4 hook() {{
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    ivec2 tile = pixel / {size};
    ivec2 p = pixel - tile * {size};
    int outputIndex = tile.y * {columns} + tile.x;
''')

        def sample(match):
            channel, x, y = map(int, match.groups())
            position = f'p + ivec2({x - 1}, {y - 1})'
            offset = f'ivec2({channel % columns}, {channel // columns})'
            return f'tap({position}, {offset})' + ('' if index else '.r')

        outputs = re.findall(r'imageStore\(out_image, output_base \+ ivec2\(\d+, \d+\), (.+)\);', layer)
        for k, result in enumerate(outputs):
            parts.append(f'    if (outputIndex == {k}) {{\n')
            lines = re.findall(rf'^    (?:V4 )?result{k} .+;', layer, re.M)
            for line in lines:
                parts.append('    ' + re.sub(r'inp_(\d+)_(\d+)_(\d+)', sample, line) + '\n')
            parts.append(f'        return {result};\n    }}\n')
        parts.append('    return vec4(0.0);\n}\n\n')
    return ''.join(parts).replace('V4', 'vec4').replace('M4', 'mat4')


def nvscaler(source):
    # A fragment needs just the 6x6 neighbourhood and four edge directions.
    # Fetch the same phase coefficients directly, without workgroup storage.
    header = re.sub(r'//!COMPUTE .*\n', '', source.split('// CS Shared variables')[0])
    edge = source[source.index('vec4 GetEdgeMap'):source.index('void LoadFilterBanksSh')]
    filters = source[source.index('float CalcLTI'):source.index('void hook()')]
    filters = re.sub(r'shCoef(Scaler|USM)\[(\w+)\]\[(\w+)\]', lambda m:
                     f'texelFetch(coef_{m[1].lower()}, ivec2({m[3]} / 4, {m[2]}), 0)[{m[3]} % 4]', filters)
    # GLSL 4.1 has neither arrays of arrays nor runtime const initialisers.
    body = re.sub(r'float p\[[46]\]\[[46]\]', 'float p[36]', (edge + filters).replace('const ', ''))
    body = re.sub(r'\bp\[([^\]]+)\]\[([^\]]+)\]', r'p[(\1) * 6 + (\2)]', body)
    body = body.replace('edge[2][2]', 'edge[4]')
    body = re.sub(r'edge\[(\d)\]\[(\d)\]', r'edge[\1 * 2 + \2]', body)
    return header + body + '''vec4 hook() {
    // Divide by HOOKED_pt rather than multiplying by HOOKED_size so this works
    // on both normalized textures and VideoToolbox sampler2DRect planes, and
    // avoids libplacebo's textureSize(sampler2DRect, 0) compile error (mpv #18903).
    vec2 source = HOOKED_pos / HOOKED_pt - vec2(0.5);
    vec2 phase = fract(source);
    ivec2 index = ivec2(phase * float(kPhaseCount));
    float p[36];
    for (int y = 0; y < 6; ++y) {
        for (int x = 0; x < 6; ++x) {
            p[y * 6 + x] = HOOKED_tex((floor(source) + vec2(x, y) - vec2(1.5)) * HOOKED_pt).r;
        }
    }
    vec4 edge[4];
    edge[0] = GetEdgeMap(p, 1, 1);
    edge[1] = GetEdgeMap(p, 1, 2);
    edge[2] = GetEdgeMap(p, 2, 1);
    edge[3] = GetEdgeMap(p, 2, 2);
    vec4 w = GetInterpEdgeMap(edge, phase.x, phase.y);
    float y = FilterNormal(p, index.x, index.y) * (1.0 - w.x - w.y - w.z - w.w);
    y += AddDirFilters(p, phase.x, phase.y, index.x, index.y, w);
    return vec4(y, 0.0, 0.0, 1.0);
}

''' + source[source.index('//!TEXTURE'):]


def bundle_shaders(shaders, destination):
    destination.mkdir()
    for name, columns, digest in [
        ('NVScaler.glsl', 0, 'bac778ec0108d272e4dad97794a3c257e65bbebd52aa762f95bce930cbd6b73c'),
        ('ArtCNN_C4F16.glsl', 2, '03d0b3d31cb82c898a94a46663021a3e8f02c5a21d69c5cfdf0208de4bfd453e'),
        ('ArtCNN_C4F32.glsl', 4, 'f773bce6cf5fe7e5e5d599a695edd40df5cd7a20c3d08c4d164d07591d5bead3'),
    ]:
        source = (shaders / name).read_text()
        if hashlib.sha256(source.encode()).hexdigest() != digest:
            raise SystemExit(f'Review Mac fragment translation for {name}')
        result = artcnn(source, columns) if columns else nvscaler(source)
        (destination / name).write_text(result)
