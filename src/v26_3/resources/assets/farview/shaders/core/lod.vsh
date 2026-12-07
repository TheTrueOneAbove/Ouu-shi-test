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

layout(location = 0) in ivec4 QuadPos;
layout(location = 1) in uvec2 QuadSize;
layout(location = 2) in vec4 QuadColor;

layout(location = 0) flat out vec4 vColor;   // rgb flat colour, a = material
layout(location = 1) out vec3 vRel;          // position relative to the camera
layout(location = 2) out vec3 vTex;          // xy: face-plane position in blocks relative to vBase, z: height above quad base
layout(location = 3) flat out vec2 vInfo;    // x: column width in blocks, y: face
layout(location = 4) flat out ivec2 vBase;   // the quad's corner on the face plane, in whole blocks (world anchored)
layout(location = 5) flat out vec4 vSprite;  // atlas rectangle of this face's texture (u0, v0, u1, v1)
layout(location = 6) flat out vec4 vTint;    // rgb: biome tint for texels, a: 1 = textured
layout(location = 7) flat out vec4 vFar;     // rgb: colour once the texture is smaller than a pixel, a: light * face shade
layout(location = 8) flat out float vGlow;    // how much of the light is block light (torches, lava...) rather than sky

// Directional shade like vanilla: down, up, north, south, west, east.
const float FACE_SHADE[6] = float[6](0.5, 1.0, 0.8, 0.8, 0.6, 0.6);

float brightness(float l) {
    l /= 15.0;
    return l / (4.0 - 3.0 * l);
}

vec2 uv16(vec4 t) {
    t = floor(t * 255.0 + 0.5);
    return vec2(t.r + t.g * 256.0, t.b + t.a * 256.0) / 65535.0;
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
    int sx = int(QuadSize.x);
    float w = float(sx & 63);
    float h = float(QuadSize.y);
    int a8 = int(floor(QuadColor.a * 255.0 + 0.5));
    int mat = a8 & 3;
    int tex = (sx >> 6) | (((a8 >> 2) & 1) << 10);

    vec3 p = vec3(float(QuadPos.x) * s, float(QuadPos.y), float(QuadPos.z) * s);
    vec2 plane;
    float up = 0.0;
    if (face < 2) {
        p.x += u * w * s;
        p.z += v * h * s;
        plane = p.xz;
    } else if (face < 4) {
        p.x += u * w * s;
        p.y += v * h;
        plane = p.xy;
        up = v * h;
    } else {
        p.z += u * w * s;
        p.y += v * h;
        plane = p.zy;
        up = v * h;
    }

    // Water's surface is 1/9 block below the top of its block, like real water.
    if (mat == 1 && (face == 1 || (face >= 2 && v > 0.5))) p.y -= 1.0 / 9.0;

    // Per-quad integer base + small local offset: the texture pattern stays exact and stable on every GPU,
    // however far the quad is from the render origin.
    vec3 p0 = vec3(float(QuadPos.x) * s, float(QuadPos.y), float(QuadPos.z) * s);
    vec2 plane0 = face < 2 ? p0.xz : (face < 4 ? p0.xy : p0.zy);
    vBase = ivec2(floor(plane0 + 0.5));
    vec3 rel = p + LodOrigin.xyz;
    vRel = rel;
    vTex = vec3(plane - vec2(vBase), up);
    vInfo = vec2(s, float(face));
    gl_Position = ProjMat * LodViewMat * vec4(rel * LodParams.w, 1.0);

    float sky = brightness(float((meta >> 7) & 15)) * LodParams.x;
    float blk = brightness(float((meta >> 11) & 15));
    float light = LodParams.y + (1.0 - LodParams.y) * max(sky, blk);
    vGlow = clamp(blk - sky, 0.0, 1.0);
    // Water is lit mostly from above; keep its sides from turning dark.
    float shade = mat == 1 ? mix(1.0, FACE_SHADE[face], 0.5) : FACE_SHADE[face];
    vColor = vec4(QuadColor.rgb, float(mat));

    if (tex > 0 && LodStyle.x > 0.0) {
        int slot = face == 1 ? 0 : (face == 0 ? 2 : 1);
        vSprite = vec4(uv16(texelFetch(LodSprites, ivec2(tex, 2 * slot), 0)),
                       uv16(texelFetch(LodSprites, ivec2(tex, 2 * slot + 1), 0)));
        vec4 avg = texelFetch(LodSprites, ivec2(tex, 6 + slot), 0);
        vec3 basis = texelFetch(LodSprites, ivec2(tex, 6), 0).rgb;
        // The stored colour is (top texture average x biome tint): dividing recovers the biome tint.
        vec3 tint = avg.a > 0.5 ? clamp(QuadColor.rgb / max(basis, vec3(0.03)), 0.0, 2.0) : vec3(1.0);
        vTint = vec4(tint, 1.0);
        vFar = vec4(avg.rgb * tint, shade * light);
    } else {
        vSprite = vec4(0.0);
        vTint = vec4(1.0, 1.0, 1.0, 0.0);
        vFar = vec4(QuadColor.rgb, shade * light);
    }
}
