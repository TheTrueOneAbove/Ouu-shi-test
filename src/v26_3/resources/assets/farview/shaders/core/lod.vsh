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

layout(location = 0) in ivec4 QuadPos;
layout(location = 1) in uvec2 QuadSize;
layout(location = 2) in vec4 QuadColor;

layout(location = 0) flat out vec4 vColor;   // rgb lit colour, a = material
layout(location = 1) out vec3 vRel;          // position relative to the camera
layout(location = 2) out vec3 vTex;          // xy: face-plane position in blocks relative to vBase, z: height above quad base
layout(location = 3) flat out vec2 vInfo;    // x: column width in blocks, y: face
layout(location = 4) flat out ivec2 vBase;   // the quad's corner on the face plane, in whole blocks (world anchored)

// Directional shade like vanilla: down, up, north, south, west, east.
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
    float mat = floor(QuadColor.a * 255.0 + 0.5);
    // Water is lit mostly from above; keep its sides from turning dark.
    float shade = mat == 1.0 ? mix(1.0, FACE_SHADE[face], 0.5) : FACE_SHADE[face];
    vColor = vec4(QuadColor.rgb * shade * light, mat);
}
