// Vantage: reads the per-vertex POS_META_COLOR_MATERIAL_NORMAL_TEXTURE and ..._OFFSET formats, see EDhApiTerrainVertexFormat.
// GlShader includes this instead of terrain_decode.glsl on OpenGL ES, so the shader never names the samplers GLES can't use.

in uvec4 vPosition;
in vec4 color;
// x: iris material id, y: face normal index, zw: block texture tile id (little endian)
in uvec4 irisData;
// xyz: offset inside the block in 256ths, w: flags, see EDhApiTerrainVertexFormat
in uvec4 offsetData;
// xy: model texture position, zw: normal, see EDhApiTerrainVertexFormat
in uvec4 uvNormal;

// false when a shader pack is active, the format has no offsets then
uniform bool uHasOffsetData;

const uint DH_MODEL_UV_FLAG = 1u;
const uint DH_FLAT_NEAR_SIDE_FLAG = 2u;

/** the part of terrain_decode.glsl's DhVertex that vert.vert uses */
struct DhVertex
{
	// in blocks
	vec3 position;
	// light and micro offset bits
	uint meta;
	vec4 color;
	uint normalIndex;
	uint textureTileId;
	uint flags;
	vec2 modelUv;
};

/** the index is unused, the attributes already hold this vertex */
DhVertex dh_decodeVertex(int vertexIndex)
{
	DhVertex vertex;
	vertex.position = vec3(vPosition.xyz);
	vertex.meta = vPosition.w;
	vertex.color = color;
	vertex.normalIndex = irisData.y;
	vertex.textureTileId = irisData.z | (irisData.w << 8u);
	vertex.flags = 0u;
	vertex.modelUv = vec2(0.0);

	if (uHasOffsetData)
	{
		vertex.flags = offsetData.w;
		vertex.position += vec3(offsetData.xyz) / 256.0;
		// model positions are signed
		if ((vertex.flags & DH_MODEL_UV_FLAG) != 0u)
		{
			vertex.position -= vec3(greaterThan(vPosition.xyz, uvec3(32767u))) * 65536.0;
		}
		vertex.modelUv = vec2(uvNormal.xy) / 255.0;
	}

	return vertex;
}
