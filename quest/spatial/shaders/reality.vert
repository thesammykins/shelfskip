#version 430
#extension GL_ARB_separate_shader_objects : enable
#extension GL_ARB_shading_language_420pack : enable

// Reserve space for the remote even at low settings. Keep enough inverse
// depth separation for the wall panels and speaker grilles in the large rooms.
#define CUSTOM_INSERT \
    if (g_MaterialUniform.matParams.x > 0.0) { \
        float level = g_MaterialUniform.matParams.x; \
        float reach = 0.65 + 0.23 * level + 0.82 * max(level - 0.5, 0.0); \
        float offset = (getClipFromWorld() * vec4(getEyeCenter(), 1.0)).z; \
        gl_Position.z += 0.85 * offset * (gl_Position.w / reach - 1.0); \
    }
#include <data/shaders/metaSpatialSdkDefaultVertex.glsl>
