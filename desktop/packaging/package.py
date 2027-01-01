"""Build a private desktop candidate. Run from the repository root."""

import argparse
import hashlib
import json
import os
import platform
import plistlib
import shutil
import subprocess
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
DESKTOP = HERE.parent
LAUNCHER = DESKTOP.parent / 'assets/launcher'
OUT = DESKTOP / 'target/packages'
WINDOWS = 'x86_64-pc-windows-gnu'
# After 0.42, for the gpu-next renderer in the embedded render API.
MAC_MPV = '26d96d4092fd89037b14eb8cf6d873bda23e0a05'


def run(*args, **kwargs):
    subprocess.run(args, check=True, **kwargs)


def output(*args, **kwargs):
    return subprocess.check_output(args, text=True, **kwargs).strip()


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fetch(path, url, expected, mirror=None):
    args = ('curl', '--proto', '=https', '-fsSL', '--retry', '3', '--connect-timeout', '15', '-o', path)
    try:
        run(*args, url)
    except subprocess.CalledProcessError:
        if not mirror:
            raise
        run(*args, mirror)
    if digest(path) != expected:
        raise SystemExit(f'Unexpected SHA-256 for {url}')


def notices(metadata):
    parts = ['Shelfskip desktop · GPL-3.0-or-later', (DESKTOP.parent / 'LICENSE').read_text()]
    shaders = DESKTOP.parent / 'rust/profiles/shaders'
    for shader in sorted(shaders.glob('*.glsl')):
        notice = shader.read_text().partition('//!')[0].strip()
        unlicensed = shader.name in ('Anime4K_AutoDownscalePre_x2.glsl', 'Anime4K_AutoDownscalePre_x4.glsl')
        required = 'https://unlicense.org' if unlicensed else 'Permission is hereby granted'
        if required not in notice:
            raise SystemExit(f'Review shader license: {shader.name}')
        parts.extend([shader.name, notice])
    for crate in metadata['packages']:
        if not crate['source']:
            continue
        name = crate['name']
        version = crate['version']
        parts.append(f"{name} {version} · {crate['license'] or 'see license file'}\n"
                     f'https://crates.io/crates/{name}/{version}')
        root = Path(crate['manifest_path']).parent
        files = sorted(p for p in root.iterdir() if p.name.upper().startswith(('LICENSE', 'COPYING', 'NOTICE')))
        if name == 'epaint_default_fonts':
            files.extend(sorted((root / 'fonts').glob('*.txt')))
        if crate['license_file'] and root / crate['license_file'] not in files:
            files.append(root / crate['license_file'])
        for file in files:
            if file.is_file():
                parts.append(file.read_text(errors='replace'))
    return '\n\n'.join(parts)


def windows(stage, exe, version, licenses):
    release = 'https://github.com/shinchiro/mpv-winbuild-cmake/releases/download/20261210/mpv-dev-x86_64-20261210-git-afd386480c.7z'
    loader = 'https://repo.msys2.org/mingw/ucrt64/mingw-w64-ucrt-x86_64-vulkan-loader-1~1.4.370.0-1-any.pkg.tar.zst'
    fetch(stage / 'mpv.7z', release, '9f7cb0c52e4e1297aa5ab2e33fe59273b81646a8d93b9361042d8d4c875d3af5')
    fetch(stage / 'loader.tar.zst', loader, 'da83d84bfc81bc2399eb5e0b7f3db3a83a713f6cd079738dd2e2c3d14a771393',
          loader.replace('repo.msys2.org', 'mirror.umd.edu/msys2'))
    run('7z', 'e', 'mpv.7z', 'libmpv-2.dll', cwd=stage)
    run('tar', 'xf', 'loader.tar.zst', 'ucrt64/bin/vulkan-1.dll', 'ucrt64/share/licenses/vulkan-loader/LICENSE', cwd=stage)
    shutil.copy(stage / 'ucrt64/bin/vulkan-1.dll', stage)
    shutil.copy(exe, stage / 'Shelfskip.exe')
    parts = [f'libmpv (GPL-2.0-or-later) with FFmpeg\n{release}\nhttps://github.com/mpv-player/mpv/tree/afd386480c']
    for name, sha in {
        'Copyright': 'bfe9ee4cceabcb8ecbfadf208d04156f73d801e6a57369a5606bb8341e204a23',
        'LICENSE.GPL': 'edaef632cbb643e4e7a221717a6c441a4c1a7c918e6e4d56debc3d8739b233f6',
        'LICENSE.LGPL': '72b672113d642cbb8ef5dcc76938db801983c56e50b1400ab930f1a64d6dc8d9',
    }.items():
        fetch(stage / name, f'https://raw.githubusercontent.com/mpv-player/mpv/afd386480c/{name}', sha)
        parts.append((stage / name).read_text())
    parts.extend([f'Vulkan Loader\n{loader}', (stage / 'ucrt64/share/licenses/vulkan-loader/LICENSE').read_text(), licenses])
    (stage / 'Notices.txt').write_text('\n\n'.join(parts))
    installer = OUT / f'Shelfskip-{version}-windows-x64-unsigned.exe'
    icon = LAUNCHER / 'windows/Shelfskip.ico'
    run('makensis', '-V2', f'-DVERSION={version}', f'-DICON={icon}', f'-DPAYLOAD={stage}', f'-DOUTPUT={installer}', HERE / 'windows.nsi')
    return installer


def linux(stage, exe, version, licenses):
    root = stage / 'package'
    run('install', '-D', exe, root / 'usr/bin/shelfskip')
    run('install', '-Dm644', HERE / 'shelfskip.desktop', root / 'usr/share/applications/com.sammykins.Shelfskip.desktop')
    shutil.copytree(LAUNCHER / 'linux/hicolor', root / 'usr/share/icons/hicolor')
    docs = root / 'usr/share/doc/shelfskip'
    docs.mkdir(parents=True)
    (docs / 'copyright').write_text(licenses)
    # Keep the distro's dynamic linker and glibc. Resolve the player and all
    # other linked libraries privately, without changing the desktop's search path.
    lib = root / 'usr/lib/shelfskip'
    lib.mkdir(parents=True)
    mpv = Path('/usr/lib') / output('dpkg-architecture', '-qDEB_HOST_MULTIARCH') / 'libmpv.so.2'
    libraries = {mpv.name: mpv.resolve(strict=True)}
    for line in output('ldd', mpv).splitlines():
        if ' => ' not in line:
            continue
        name, _, path, *_ = line.split()
        libraries[name] = Path(path).resolve(strict=True)
    packages = set()
    for name, path in libraries.items():
        package = output('dpkg-query', '-S', path).split(':')[0]
        if package == 'libc6':
            continue
        packages.add(package)
        shutil.copyfile(path, lib / name)
        run('patchelf', '--set-rpath', '$ORIGIN', lib / name)
    with (docs / 'copyright').open('a') as notices:
        for package in sorted(packages):
            version_info = output('dpkg-query', '-W', package)
            notice = Path('/usr/share/doc') / package / 'copyright'
            notices.write(f'\n\n{version_info}\n' + notice.read_text(errors='replace'))
    (stage / 'debian').mkdir()
    (stage / 'debian/control').write_text('Source: shelfskip\n')
    (root / 'DEBIAN').mkdir()
    deps = output('dpkg-shlibdeps', '-O', 'package/usr/bin/shelfskip', cwd=stage).removeprefix('shlibs:Depends=')
    arch = output('dpkg', '--print-architecture')
    (root / 'DEBIAN/control').write_text(f'''Package: shelfskip
Version: {version}
Architecture: {arch}
Maintainer: Shelfskip <noreply@users.noreply.github.com>
Depends: {deps}, libegl1, ca-certificates, fontconfig-config, librsvg2-common, libasound2-data, libspa-0.2-modules, mesa-vulkan-drivers | vulkan-icd
Description: Shelfskip desktop media player
''')
    deb = OUT / f'shelfskip_{version}_{arch}.deb'
    run('dpkg-deb', '--build', '--root-owner-group', root, deb)
    return deb


def mac_mpv(brew):
    """Build libmpv against Homebrew's FFmpeg and libplacebo. Return its install root."""
    source = OUT.parent / 'libmpv/source'
    root = OUT.parent / 'libmpv/mpv' / MAC_MPV
    shutil.rmtree(OUT.parent / 'libmpv', ignore_errors=True)
    source.mkdir(parents=True)
    # Git checks the contents against the commit hash.
    run('git', 'init', '-q', cwd=source)
    run('git', 'fetch', '-q', '--depth', '1', 'https://github.com/mpv-player/mpv', MAC_MPV, cwd=source)
    run('git', 'checkout', '-q', 'FETCH_HEAD', cwd=source)
    for patch in sorted((HERE / 'patches').glob('mpv-*.patch')):
        run('git', 'apply', str(patch), cwd=source)
    # The full FFmpeg must win over the smaller one other formulas pull in.
    paths = [brew / name / 'lib/pkgconfig' for name in ('ffmpeg-full', 'libplacebo', 'libarchive')]
    env = os.environ | {'PKG_CONFIG_PATH': ':'.join(map(str, paths))}
    enabled = ['gl', 'gl-cocoa', 'plain-gl', 'videotoolbox-gl', 'cocoa', 'swift-build', 'vulkan', 'coreaudio',
               'lcms2', 'libarchive', 'libbluray', 'rubberband', 'uchardet', 'zimg', 'jpeg', 'iconv']
    run('meson', 'setup', 'build', '--prefix', root, '--libdir', 'lib', '--buildtype', 'release',
        '-Dlibmpv=true', '-Dcplayer=false', '-Dlua=disabled', '-Djavascript=disabled', '-Dvapoursynth=disabled',
        '-Dmanpage-build=disabled', '-Dbuild-date=false', '-Dswift-flags=-target arm64-apple-macosx15.0',
        *(f'-D{name}=enabled' for name in enabled), cwd=source, env=env)
    run('meson', 'install', '-C', 'build', cwd=source, env=env)
    for name in ('Copyright', 'LICENSE.GPL', 'LICENSE.LGPL'):
        shutil.copy(source / name, root)
    return root


def mac_runtime(contents):
    # Reuse the exact codec build and its matching notices on offline build Macs.
    if previous := os.environ.get('SHELFSKIP_MPV_APP'):
        app = Path(previous)
        run('codesign', '--verify', '--deep', '--strict', app)
        old = app / 'Contents'
        notice, marker, _ = (old / 'Resources/Notices.txt').read_text().partition('Shelfskip desktop · GPL-3.0-or-later')
        if not marker or not notice.strip():
            raise SystemExit('Missing bundled codec notices')
        shutil.copytree(old / 'Frameworks', contents / 'Frameworks', dirs_exist_ok=True)
        shutil.copytree(old / 'Resources/vulkan', contents / 'Resources/vulkan')
        return notice.rstrip()
    prefix = Path(output('brew', '--prefix')) / 'opt'
    frameworks = contents / 'Frameworks'
    # Vulkan discovers its driver through a manifest, not a Mach-O load command.
    driver = prefix / 'molten-vk'
    manifest = driver / 'etc/vulkan/icd.d/MoltenVK_icd.json'
    data = json.loads(manifest.read_text())
    data['ICD']['library_path'] = '../../../Frameworks/libMoltenVK.dylib'
    icd = contents / 'Resources/vulkan/icd.d'
    icd.mkdir(parents=True)
    (icd / manifest.name).write_text(json.dumps(data, indent=2))

    mpv = mac_mpv(prefix)
    pending = [mpv / 'lib/libmpv.2.dylib', driver / 'lib/libMoltenVK.dylib']
    bundled = {}
    formulas = set()
    while pending:
        source = pending.pop()
        name = source.name
        real = source.resolve(strict=True)
        if name in bundled:
            if bundled[name] != real:
                raise SystemExit(f'Conflicting libraries: {source} and {bundled[name]}')
            continue
        bundled[name] = real
        formulas.add(real.parents[1])
        dest = frameworks / name
        shutil.copyfile(real, dest)
        edits = ['-id', '@rpath/' + name]
        # The first entry after the header is the dylib's own install name.
        for line in output('otool', '-L', real).splitlines()[2:]:
            dep = line.strip().split(' (compatibility version')[0]
            if dep.startswith(('/System/Library/', '/usr/lib/')):
                continue
            path = Path(dep)
            if dep.startswith(('@rpath/', '@loader_path/')):
                path = real.parent / path.name
            # The same FFmpeg with libplacebo, which converts Dolby Vision profile 5.
            if (full := prefix / 'ffmpeg-full/lib' / path.name).is_file():
                path = full
            pending.append(path)
            edits.extend(['-change', dep, '@loader_path/' + path.name])
        run('install_name_tool', *edits, dest)
        run('codesign', '--force', '--sign', '-', dest)

    notices = []
    for root in sorted(formulas):
        name = root.parent.name
        url = f'https://github.com/mpv-player/mpv/tree/{MAC_MPV}' if root == mpv else f'https://formulae.brew.sh/formula/{name}'
        notices.append(f'{name} {root.name}\n{url}')
        names = ('COPYING', 'COPYRIGHT', 'LICENCE', 'LICENSE', 'LGPL', 'NOTICE')
        files = [f for f in sorted(root.iterdir()) if f.is_file() and f.name.upper().startswith(names)]
        # Homebrew's Leptonica carries its license only in the public header.
        header = root / 'include/leptonica/allheaders.h'
        if not files and header.is_file():
            notices.append(header.read_text().partition('*/')[0])
        elif not files:
            raise SystemExit(f'Missing license for {root}')
        for file in files + sorted(root.glob('AUTHORS*')):
            notices.append(file.read_text(errors='replace'))
    return '\n\n'.join(notices)


def check_macos_floor(contents):
    # A cached codec can require a newer OS than the Swift executable.
    for path in contents.rglob('*'):
        if not path.is_file():
            continue
        with path.open('rb') as file:
            magic = file.read(4)
        if magic not in (b'\xcf\xfa\xed\xfe', b'\xca\xfe\xba\xbe', b'\xca\xfe\xba\xbf'):
            continue
        commands = output('otool', '-arch', 'arm64', '-l', path).splitlines()
        floors = [line.split()[1] for line in commands if line.strip().startswith('minos ')]
        if len(floors) != 1 or tuple(map(int, floors[0].split('.'))) > (15, 0, 0):
            raise SystemExit(f'Expected macOS 15.0 or earlier: {path} has minos {floors}')


def macos(stage, exe, version, licenses):
    from mac_shaders import bundle_shaders

    app = stage / 'Shelfskip.app'
    contents = app / 'Contents'
    for folder in ['MacOS', 'Resources', 'Frameworks']:
        (contents / folder).mkdir(parents=True)
    run('xcrun', 'swiftc', '-swift-version', '6', '-target', 'arm64-apple-macosx15',
        '-O', '-whole-module-optimization', '-parse-as-library', '-import-objc-header',
        DESKTOP / 'include/shelfskip.h', *sorted((DESKTOP / 'macos').glob('*.swift')),
        exe.parent / 'libshelfskip_desktop.a', '-framework', 'Security', '-framework', 'Carbon',
        '-framework', 'MediaPlayer',
        '-framework', 'ApplicationServices', '-liconv', '-Xlinker', '-dead_strip',
        '-o', contents / 'MacOS/shelfskip')
    resources = contents / 'Resources'
    cue = DESKTOP.parent / 'assets/cue'
    shutil.copytree(cue / 'res/font', resources / 'Cue')
    shutil.copytree(cue / 'svg', resources / 'Cue', dirs_exist_ok=True)
    shutil.copy(DESKTOP / 'assets/wall.webp', resources)
    shutil.copy(DESKTOP / 'release-notes.txt', resources)
    shutil.copy(LAUNCHER / 'macos/Shelfskip.icns', resources)
    bundle_shaders(DESKTOP.parent / 'rust/profiles/shaders', resources / 'Shaders')
    (contents / 'Resources/Notices.txt').write_text(mac_runtime(contents) + '\n\n' + licenses)
    (contents / 'Info.plist').write_bytes(plistlib.dumps(dict(
        CFBundleExecutable='shelfskip', CFBundleIdentifier='com.sammykins.shelfskip',
        CFBundleIconFile='Shelfskip.icns',
        CFBundleName='Shelfskip', CFBundlePackageType='APPL',
        CFBundleShortVersionString=version, CFBundleVersion=version,
        NSHighResolutionCapable=True, LSMinimumSystemVersion='15.0',
        NSLocalNetworkUsageDescription='Connect to your media servers and discover playback devices.',
        NSBonjourServices=['_googlecast._tcp'],
        # MoltenVK 1.4.2 crashes in the virtual Apple GPU on the first frame
        # with Metal heaps enabled. Use ordinary texture allocations instead.
        # MPVBUNDLE also prevents mpv from replacing the Dock icon on playback.
        LSEnvironment={'MVK_CONFIG_USE_MTLHEAP': '0', 'MPVBUNDLE': 'true'},
    )))
    check_macos_floor(contents)
    run('codesign', '--force', '--sign', '-', app)
    run('codesign', '--verify', '--deep', '--strict', app)
    run(contents / 'MacOS/shelfskip', '--check-mpv')
    archive = OUT / f'Shelfskip-{version}-macos-{platform.machine()}-adhoc.zip'
    run('ditto', '-c', '-k', '--keepParent', app, archive)
    return archive


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=['linux', 'windows', 'macos'])
    target = parser.parse_args().platform
    triple = WINDOWS if target == 'windows' else output('rustc', '-vV').split('host: ')[1].splitlines()[0]
    flags = ['--locked', '--manifest-path', DESKTOP / 'Cargo.toml']
    if target == 'macos' and triple != 'aarch64-apple-darwin':
        raise SystemExit('Build the Apple Silicon app on an arm64 Mac')
    if target == 'macos':
        os.environ['MACOSX_DEPLOYMENT_TARGET'] = '15.0'
    else:
        flags.extend(['--features', f'{target}-shell'])
    name = 'shelfskip-windows' if target == 'windows' else 'shelfskip'
    products = ['--lib'] if target == 'macos' else ['--bin', name]
    run('cargo', 'build', *flags, '--release', *products, '--target', triple)
    meta = json.loads(output('cargo', 'metadata', *flags, '--format-version', '1', '--filter-platform', triple))
    version = next(c['version'] for c in meta['packages'] if c['name'] == 'shelfskip-desktop')
    binary = Path(meta['target_directory']) / triple / 'release' / (name + '.exe' if target == 'windows' else name)
    OUT.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=OUT) as tmp:
        package = {'linux': linux, 'macos': macos, 'windows': windows}[target]
        result = package(Path(tmp), binary, version, notices(meta))
    result.with_suffix(result.suffix + '.sha256').write_text(f'{digest(result)}  {result.name}\n')
    print(result)
