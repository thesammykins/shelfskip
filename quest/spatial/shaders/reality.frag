#version 430
#extension GL_ARB_separate_shader_objects : enable
#extension GL_ARB_shading_language_420pack : enable

#include <data/shaders/metaSpatialSdkFragmentBase.glsl>

void main() {
    vec3 color = texture(albedoSampler, vertexOut.albedoCoord).rgb * vertexOut.color.rgb;
    float opacity = 1.0 - smoothstep(0.85, 1.0, g_MaterialUniform.matParams.x);
    outColor = vec4(color * opacity, opacity);
}
