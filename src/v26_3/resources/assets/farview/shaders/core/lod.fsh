#version 330
#extension GL_ARB_separate_shader_objects : require

// Phones (GLES via translation layers) may default to medium precision; LOD coordinates need full floats.
precision highp float;
precision highp int;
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

// Per batch:
//   LodViewMat  view rotation
//   LodOrigin   origin relative to the camera (xyz), vanilla clip radius (w)
//   LodParams   daylight, ambient, unused, depth push
//   LodStyle    noise texture strength, water opacity, shading (AO) strength, unused
layout(std140) uniform FarViewFrame {
    mat4 LodViewMat;
    vec4 LodOrigin;
    vec4 LodParams;
    vec4 LodStyle;
};

layout(location = 0) flat in vec4 vColor;
layout(location = 1) in vec3 vRel;
layout(location = 2) in vec3 vTex;
layout(location = 3) flat in vec2 vInfo;
layout(location = 4) flat in ivec2 vBase;

layout(location = 0) out vec4 fragColor;

float linear_fog(float d, float start, float end) {
    return d <= start ? 0.0 : (d >= end ? 1.0 : (d - start) / (end - start));
}

// Integer hash of a cell: stable on every GPU (no sin() precision issues on mobile).
float hash(ivec2 c) {
    uint x = uint(c.x) * 0x27d4eb2du ^ uint(c.y) * 0x165667b1u;
    x ^= x >> 15u;
    x *= 0x2c1b3c6du;
    x ^= x >> 12u;
    return float(x & 0xFFFFu) * (1.0 / 65535.0) - 0.5;
}

void main() {
#ifdef LOD_CLIP
    // Inside vanilla's render distance the real chunks are drawn; LODs only fill what is still missing.
    if (dot(vRel.xz, vRel.xz) < LodOrigin.w * LodOrigin.w) discard;
#endif
    vec3 rgb = vColor.rgb;
    float mat = vColor.a;

    // ---- Procedural block texture ----
    // One random tone per block plus a finer 4x4 "pixel" layer, like a blurred block texture. Both fade out
    // once a cell gets smaller than a pixel, so distant terrain never shimmers.
    float strength = LodStyle.x * (mat == 2.0 ? 1.7 : (mat == 1.0 ? 0.35 : 1.0));
    if (strength > 0.0) {
        vec2 t = vTex.xy;
        vec2 fw = fwidth(t);
        float px = max(fw.x, fw.y);
        ivec2 cell = vBase + ivec2(floor(t + 0.001));
        float block = hash(cell + ivec2(int(vInfo.y) * 7919, 0));
        float fine = hash(vBase * 4 + ivec2(floor(t * 4.0 + 0.001)));
        // Fade each layer out while its cells are still several pixels wide, so it never aliases
        // (no shimmering or crawling while you move).
        float n = block * (1.0 - smoothstep(0.15, 0.45, px)) * 0.16
                + fine * (1.0 - smoothstep(0.04, 0.11, px)) * 0.10;
        rgb *= 1.0 + n * strength;
    }

    // ---- Shading: soft occlusion where a wall meets the ground in front of it ----
    if (LodStyle.z > 0.0 && vInfo.y >= 2.0 && mat != 1.0) {
        float reach = 2.5 * min(vInfo.x, 4.0);
        float ao = 1.0 - smoothstep(0.0, reach, vTex.z);
        rgb *= 1.0 - 0.38 * LodStyle.z * ao;
    }

    float sph = length(vRel);
    float cyl = max(length(vRel.xz), abs(vRel.y));
    float fog = max(linear_fog(sph, FogEnvironmentalStart, FogEnvironmentalEnd),
                    linear_fog(cyl, FogRenderDistanceStart, FogRenderDistanceEnd));
    rgb = mix(rgb, FogColor.rgb, fog * FogColor.a);
#ifdef LOD_WATER
    // Fully fogged water turns opaque so it blends into the horizon like land.
    fragColor = vec4(rgb, mix(LodStyle.y, 1.0, fog * FogColor.a));
#else
    fragColor = vec4(rgb, 1.0);
#endif
}
