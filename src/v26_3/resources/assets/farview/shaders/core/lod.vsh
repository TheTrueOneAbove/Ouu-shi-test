#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform Projection {
    mat4 ProjMat;
};

layout(std140) uniform Fog {
    vec4 FogColor;
    float FogEnvironmentalStart;
    float FogEnvironmentalEnd;
    float FogRenderDistanceStart;
    float FogRenderDistanceEnd;
    float FogSkyEnd;
    float FogCloudsEnd;
};

// Per batch: view rotation, origin relative to the camera (xyz) + vanilla clip radius (w),
// and (daylight, ambient, unused, depth push).
layout(std140) uniform FarViewFrame {
    mat4 LodViewMat;
    vec4 LodOrigin;
    vec4 LodParams;
};

layout(location = 0) in ivec4 QuadPos;
layout(location = 1) in uvec2 QuadSize;
layout(location = 2) in vec4 QuadColor;

layout(location = 0) flat out vec4 vColor;
layout(location = 1) out vec3 vRel;

const float FACE_SHADE[6] = float[6](0.5, 1.0, 0.8, 0.8, 0.6, 0.6);

float brightness(float l) {
    l /= 15.0;
    return l / (4.0 - 3.0 * l);
}

void main() {
    int meta = QuadPos.w;
    int face = meta & 7;
    int level = (meta >> 3) & 15;
    float s = float(1 << level);
    int vid = gl_VertexIndex & 3;
    float u = float(vid & 1);
    float v = float(vid >> 1);
    // Flip u where needed so every quad winds counter-clockwise seen from outside.
    if (face == 1 || face == 2 || face == 5) u = 1.0 - u;
    float w = float(QuadSize.x);
    float h = float(QuadSize.y);

    vec3 p = vec3(float(QuadPos.x) * s, float(QuadPos.y), float(QuadPos.z) * s);
    if (face < 2) {
        p.x += u * w * s;
        p.z += v * h * s;
    } else if (face < 4) {
        p.x += u * w * s;
        p.y += v * h;
    } else {
        p.z += u * w * s;
        p.y += v * h;
    }

    vec3 rel = p + LodOrigin.xyz;
    vRel = rel;
    gl_Position = ProjMat * LodViewMat * vec4(rel * LodParams.w, 1.0);

    float sky = brightness(float((meta >> 7) & 15)) * LodParams.x;
    float blk = brightness(float((meta >> 11) & 15));
    float light = LodParams.y + (1.0 - LodParams.y) * max(sky, blk);
    vec3 rgb = QuadColor.rgb * FACE_SHADE[face] * light;
    vColor = vec4(rgb, 1.0);
}
