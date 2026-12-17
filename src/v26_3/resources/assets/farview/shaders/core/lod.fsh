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
//   LodParams   daylight, ambient, texture fade start (blocks per pixel), depth push
//   LodStyle    block texture strength, water opacity, shading (AO) strength, water texture's own opacity
layout(std140) uniform FarViewFrame {
    mat4 LodViewMat;
    vec4 LodOrigin;
    vec4 LodParams;
    vec4 LodStyle;
};

uniform sampler2D Sampler0;    // block atlas (vanilla's, so resource packs and animations just work)
uniform sampler2D LodSprites;  // per block: sprite rectangles and average colours, see BlockColors

layout(location = 0) flat in vec4 vColor;
layout(location = 1) in vec3 vRel;
layout(location = 2) in vec3 vTex;
layout(location = 3) flat in vec2 vInfo;
layout(location = 4) flat in ivec2 vBase;
layout(location = 5) flat in vec4 vSprite;
layout(location = 6) flat in vec4 vTint;
layout(location = 7) flat in vec4 vFar;
layout(location = 8) flat in float vGlow;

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
    if (dot(vRel, vRel) < LodOrigin.w * LodOrigin.w) discard; // spherical: vanilla culls far-below chunks too
#endif
    float mat = vColor.a;
    int face = int(vInfo.y);
    vec2 t = vTex.xy;
    vec2 gx = dFdx(t), gy = dFdy(t);
    vec2 fw = abs(gx) + abs(gy);
    float px = max(fw.x, fw.y); // blocks per pixel
    vec3 rgb;
    float alpha = LodStyle.y;

    if (vTint.a > 0.5) {
        // ---- Real block texture, one tile per block, straight from the game's atlas ----
        vec2 f = fract(t);
        vec2 st;
        if (face < 2) st = f;
        else if (face < 4) st = vec2(face == 2 ? 1.0 - f.x : f.x, 1.0 - f.y);
        else st = vec2(face == 4 ? f.x : 1.0 - f.x, 1.0 - f.y);
        vec2 size = vSprite.zw - vSprite.xy;
        vec2 uv = vSprite.xy + clamp(st, vec2(0.002), vec2(0.998)) * size;
        // Gradients from the continuous position (not the wrapped one), so mipmaps work without seams.
        // Once a block is only a few pixels big, fade to its average colour: no shimmer, no moire.
        float fade = smoothstep(LodParams.z, LodParams.z * 3.0, px);
        if (fade >= 1.0 || LodStyle.x <= 0.0) {
            // Far away (most pixels on screen): skip the texture fetch entirely.
            rgb = vFar.rgb;
        } else {
            vec4 tx = textureGrad(Sampler0, uv, gx * size, gy * size);
            vec3 c = tx.rgb * vTint.rgb;
            // Leaves: see-through texels show the dark inside of the canopy, like "fast" leaves.
            if (mat == 2.0 && tx.a < 0.5) c = vFar.rgb * 0.55;
            rgb = mix(c, vFar.rgb, max(fade, 1.0 - clamp(LodStyle.x, 0.0, 1.0)));
            if (mat == 1.0) alpha = mix(clamp(tx.a * LodStyle.y / max(LodStyle.w, 0.05), 0.0, 1.0), LodStyle.y, fade);
        }
    } else {
        rgb = vColor.rgb;
        // ---- No texture known (modded block): procedural per-block tone instead ----
        float strength = LodStyle.x * (mat == 2.0 ? 1.7 : (mat == 1.0 ? 0.35 : 1.0));
        if (strength > 0.0) {
            ivec2 cell = vBase + ivec2(floor(t + 0.001));
            float block = hash(cell + ivec2(face * 7919, 0));
            float n = block * (1.0 - smoothstep(0.15, 0.45, px)) * 0.16;
            rgb *= 1.0 + n * strength;
        }
    }
    rgb *= vFar.a;
    // Block light (torches, lava, glowstone...) is warm and shows through the dark, like in the real world.
    rgb *= mix(vec3(1.0), vec3(1.3, 1.05, 0.72), vGlow);

    // ---- Shading: soft contact shadow along the bottom block of a wall ----
    if (LodStyle.z > 0.0 && face >= 2 && mat != 1.0) {
        float reach = min(vInfo.x, 2.0);
        float ao = 1.0 - smoothstep(0.0, reach, vTex.z);
        ao *= 1.0 - smoothstep(0.3, 1.0, px); // a 1-2 pixel tall shadow only aliases into dark lines: fade it out
        rgb *= 1.0 - 0.22 * LodStyle.z * ao;
    }

    float sph = length(vRel);
    float cyl = max(length(vRel.xz), abs(vRel.y));
    float fog = max(linear_fog(sph, FogEnvironmentalStart, FogEnvironmentalEnd),
                    linear_fog(cyl, FogRenderDistanceStart, FogRenderDistanceEnd));
    rgb = mix(rgb, FogColor.rgb, fog * FogColor.a);
#ifdef LOD_WATER
    // Fully fogged water turns opaque so it blends into the horizon like land.
    fragColor = vec4(rgb, mix(alpha, 1.0, fog * FogColor.a));
#else
    fragColor = vec4(rgb, 1.0);
#endif
}
