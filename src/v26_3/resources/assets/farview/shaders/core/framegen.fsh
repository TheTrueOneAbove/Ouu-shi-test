#version 330
#extension GL_ARB_separate_shader_objects : require

precision highp float;

// Rows of the rotation from the predicted view to the captured view, then (tan half-FOV x, y).
layout(std140) uniform FrameGen {
    vec4 Row0;
    vec4 Row1;
    vec4 Row2;
    vec4 TanHalf;
};

uniform sampler2D WorldSampler; // frame before the GUI
uniform sampler2D FinalSampler; // same frame with the GUI

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    vec4 fin = texture(FinalSampler, texCoord);
    vec4 world = texture(WorldSampler, texCoord);
    // Pixels the GUI changed stay as they are.
    if (any(greaterThan(abs(fin.rgb - world.rgb), vec3(1.5 / 255.0)))) {
        fragColor = fin;
        return;
    }
    vec3 d = vec3((texCoord * 2.0 - 1.0) * TanHalf.xy, -1.0);
    vec3 o = vec3(dot(Row0.xyz, d), dot(Row1.xyz, d), dot(Row2.xyz, d));
    if (o.z > -1e-4) {
        fragColor = world;
        return;
    }
    vec2 uv = (o.xy / -o.z) / TanHalf.xy * 0.5 + 0.5;
    fragColor = vec4(texture(WorldSampler, clamp(uv, vec2(0.0), vec2(1.0))).rgb, 1.0);
}
