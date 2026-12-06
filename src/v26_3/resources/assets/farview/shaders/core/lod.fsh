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

layout(location = 0) flat in vec4 vColor;
layout(location = 1) in vec3 vRel;

layout(location = 0) out vec4 fragColor;

float linear_fog(float d, float start, float end) {
    return d <= start ? 0.0 : (d >= end ? 1.0 : (d - start) / (end - start));
}

void main() {
#ifdef LOD_CLIP
    // Inside vanilla's render distance the real chunks are drawn; LODs only fill what is still missing.
    if (dot(vRel.xz, vRel.xz) < LodOrigin.w * LodOrigin.w) discard;
#endif
    float sph = length(vRel);
    float cyl = max(length(vRel.xz), abs(vRel.y));
    float fog = max(linear_fog(sph, FogEnvironmentalStart, FogEnvironmentalEnd),
                    linear_fog(cyl, FogRenderDistanceStart, FogRenderDistanceEnd));
    fragColor = vec4(mix(vColor.rgb, FogColor.rgb, fog * FogColor.a), 1.0);
}
