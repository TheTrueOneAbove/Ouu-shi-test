package dev.farview.v;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.farview.FarView;
import dev.farview.render.RenderBackend;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.system.MemoryStack;

/**
 * OpenGL backend for 1.20.1: one instanced quad draw per node out of a single big vertex buffer (the "arena"),
 * with the same 16-byte quads and the same shader logic as the newer game versions.
 */
public final class GpuBackend implements RenderBackend {
	/** Projection used for the LODs: the game's field of view and aspect, but with a far plane that reaches the LOD edge. */
	public static final Matrix4f PROJECTION = new Matrix4f();
	/** Fog for the LODs, set by the render hook: environmental start/end (blocks), render-distance start/end. */
	public static final float[] FOG = {1.0e9f, 1.0e9f, 1.0e9f, 1.0e9f};

	private final String renderer;
	private int arena, arenaCap;
	private int vao;
	private int spriteTex;
	private final float[] slots = new float[64 * 28];
	private int slotCount;
	private final int[] programs = new int[4];
	private final int[][] locs = new int[4][];
	private static final String[] UNIFORMS = {"ProjMat", "FogColor", "FogParams", "LodViewMat", "LodOrigin", "LodParams", "LodStyle", "Sampler0", "LodSprites"};

	public GpuBackend() {
		renderer = GL11.glGetString(GL11.GL_RENDERER);
	}

	@Override public String deviceName() { return renderer == null ? "OpenGL" : renderer; }
	@Override public String backendName() { return "OpenGL " + GL11.glGetString(GL11.GL_VERSION); }
	@Override public boolean supportsIndirect() { return false; }
	@Override public boolean supportsBaseInstance() { return false; }
	@Override public long arenaSize() { return arenaCap; }

	@Override
	public boolean resizeArena(long newSize, long keepBytes) {
		if (newSize > Integer.MAX_VALUE - 16) return false;
		try {
			int fresh = GL15.glGenBuffers();
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, fresh);
			GL15.glBufferData(GL15.GL_ARRAY_BUFFER, newSize, GL15.GL_DYNAMIC_DRAW);
			if (GL11.glGetError() != GL11.GL_NO_ERROR) {
				GL15.glDeleteBuffers(fresh);
				return false;
			}
			if (arena != 0) {
				if (keepBytes > 0) {
					GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, arena);
					GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, fresh);
					GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, 0, 0, Math.min(keepBytes, Math.min(arenaCap, newSize)));
					GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
					GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
				}
				GL15.glDeleteBuffers(arena);
			}
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
			arena = fresh;
			arenaCap = (int) newSize;
			return true;
		} catch (Throwable t) {
			FarView.LOG.warn("Could not allocate {} MB of LOD geometry memory", newSize >> 20, t);
			return false;
		}
	}

	@Override
	public boolean move(long from, long to, long bytes) {
		if (arena == 0) return false;
		GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, arena);
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, arena);
		GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, from, to, bytes);
		GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
		return true;
	}

	@Override
	public void upload(long offset, ByteBuffer data) {
		if (arena == 0 || data == null || !data.hasRemaining()) return;
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arena);
		GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, offset, data.duplicate());
		GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
	}

	@Override
	public void prepareFrame(ByteBuffer uniformData, int batches, ByteBuffer commandData, int count) {
		slotCount = Math.min(batches, 64);
		for (int i = 0; i < slotCount; i++) {
			int base = i * UNIFORM_SLOT;
			for (int k = 0; k < 28; k++) slots[i * 28 + k] = uniformData.getFloat(base + k * 4);
		}
	}

	@Override
	public void uploadSpriteTable(int[] argb, int width, int height) {
		if (spriteTex == 0) spriteTex = GL11.glGenTextures();
		ByteBuffer buf = org.lwjgl.system.MemoryUtil.memAlloc(width * height * 4);
		try {
			for (int i = 0; i < width * height; i++) {
				int c = argb[i]; // ARGB -> RGBA bytes
				buf.put((byte) (c >>> 16)).put((byte) (c >>> 8)).put((byte) c).put((byte) (c >>> 24));
			}
			buf.flip();
			int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, spriteTex);
			GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
			GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
			GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
		} finally {
			org.lwjgl.system.MemoryUtil.memFree(buf);
		}
	}

	private static String source(String name) {
		try (InputStream in = GpuBackend.class.getResourceAsStream("/assets/farview/shaders/gl/" + name)) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (Exception e) {
			throw new IllegalStateException("missing shader " + name, e);
		}
	}

	private static int compile(int type, String src) {
		int s = GL20.glCreateShader(type);
		GL20.glShaderSource(s, src);
		GL20.glCompileShader(s);
		if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == 0) {
			String log = GL20.glGetShaderInfoLog(s);
			GL20.glDeleteShader(s);
			throw new IllegalStateException("LOD shader failed to compile: " + log);
		}
		return s;
	}

	private int program(boolean clip, boolean water) {
		int key = (clip ? 1 : 0) | (water ? 2 : 0);
		if (programs[key] != 0) return programs[key];
		String defs = (clip ? "#define LOD_CLIP\n" : "") + (water ? "#define LOD_WATER\n" : "");
		String vs = source("lod.vsh"), fs = source("lod.fsh");
		// defines go right after the #version line
		vs = vs.replaceFirst("(#version [^\n]*\n)", "$1" + defs);
		fs = fs.replaceFirst("(#version [^\n]*\n)", "$1" + defs);
		int v = compile(GL20.GL_VERTEX_SHADER, vs), f = compile(GL20.GL_FRAGMENT_SHADER, fs);
		int p = GL20.glCreateProgram();
		GL20.glAttachShader(p, v);
		GL20.glAttachShader(p, f);
		GL20.glBindAttribLocation(p, 0, "QuadPos");
		GL20.glBindAttribLocation(p, 1, "QuadSize");
		GL20.glBindAttribLocation(p, 2, "QuadColor");
		GL20.glLinkProgram(p);
		if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == 0) {
			throw new IllegalStateException("LOD shader failed to link: " + GL20.glGetProgramInfoLog(p));
		}
		GL20.glDeleteShader(v);
		GL20.glDeleteShader(f);
		int[] l = new int[UNIFORMS.length];
		for (int i = 0; i < l.length; i++) l[i] = GL20.glGetUniformLocation(p, UNIFORMS[i]);
		locs[key] = l;
		return programs[key] = p;
	}

	@Override
	public void draw(Object pass, Batch[] batches, int batchCount, int[] cmds, int phase) {
		if (arena == 0) return;
		if (vao == 0) vao = GL30.glGenVertexArrays();
		int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
		int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
		int prevArray = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
		int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		int prevTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
		GL13.glActiveTexture(GL13.GL_TEXTURE1);
		int prevTex1 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
		GL13.glActiveTexture(GL13.GL_TEXTURE0);
		boolean blend = GL11.glIsEnabled(GL11.GL_BLEND), cull = GL11.glIsEnabled(GL11.GL_CULL_FACE), depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
		boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
		// With a shader pack the game draws into several colour buffers; LODs only fill the first, and writing to
		// the others would leave undefined values there.
		int[] prevBuffers = null;
		if (GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING) != 0) {
			prevBuffers = new int[8];
			for (int i = 0; i < 8; i++) prevBuffers[i] = GL11.glGetInteger(GL20.GL_DRAW_BUFFER0 + i);
			GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			GL30.glBindVertexArray(vao);
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arena);
			GL20.glEnableVertexAttribArray(0);
			GL20.glEnableVertexAttribArray(1);
			GL20.glEnableVertexAttribArray(2);
			for (int i = 3; i < 8; i++) GL20.glDisableVertexAttribArray(i);
			org.lwjgl.opengl.GL33.glVertexAttribDivisor(0, 1);
			org.lwjgl.opengl.GL33.glVertexAttribDivisor(1, 1);
			org.lwjgl.opengl.GL33.glVertexAttribDivisor(2, 1);
			RenderSystem.enableDepthTest();
			RenderSystem.depthFunc(GL11.GL_LEQUAL);
			RenderSystem.disableCull();
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getId());
			GL13.glActiveTexture(GL13.GL_TEXTURE1);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, spriteTex);
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			float[] fogColor = RenderSystem.getShaderFogColor();
			float[] m = new float[16];
			java.nio.FloatBuffer fb = stack.mallocFloat(16);
			int lastProgram = -1;
			for (int b = 0; b < batchCount; b++) {
				Batch batch = batches[b];
				if (!RenderBackend.inPhase(batch, phase) || batch.uniformSlot >= slotCount) continue;
				boolean water = batch.water;
				int key = (batch.clip ? 1 : 0) | (water ? 2 : 0);
				int p = program(batch.clip, water);
				int[] l = locs[key];
				if (p != lastProgram) {
					GL20.glUseProgram(p);
					lastProgram = p;
					GL20.glUniform1i(l[7], 0);
					GL20.glUniform1i(l[8], 1);
					PROJECTION.get(fb);
					GL20.glUniformMatrix4fv(l[0], false, fb);
					GL20.glUniform4f(l[1], fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
					GL20.glUniform4f(l[2], FOG[0], FOG[1], FOG[2], FOG[3]);
				}
				int s = batch.uniformSlot * 28;
				System.arraycopy(slots, s, m, 0, 16);
				fb.clear();
				fb.put(m).flip();
				GL20.glUniformMatrix4fv(l[3], false, fb);
				GL20.glUniform4f(l[4], slots[s + 16], slots[s + 17], slots[s + 18], slots[s + 19]);
				GL20.glUniform4f(l[5], slots[s + 20], slots[s + 21], slots[s + 22], slots[s + 23]);
				GL20.glUniform4f(l[6], slots[s + 24], slots[s + 25], slots[s + 26], slots[s + 27]);
				if (water) {
					RenderSystem.enableBlend();
					RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
						GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
					RenderSystem.depthMask(false);
				} else {
					RenderSystem.disableBlend();
					RenderSystem.depthMask(true);
				}
				for (int c = batch.firstCommand, e = c + batch.commandCount; c < e; c++) {
					int n = cmds[c * 4 + 1];
					long first = (long) cmds[c * 4 + 3] * 16L;
					GL30.glVertexAttribIPointer(0, 4, GL11.GL_SHORT, 16, first);
					GL30.glVertexAttribIPointer(1, 2, GL11.GL_UNSIGNED_SHORT, 16, first + 8);
					GL20.glVertexAttribPointer(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, first + 12);
					org.lwjgl.opengl.GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, n);
				}
			}
		} finally {
			if (prevBuffers != null) GL20.glDrawBuffers(prevBuffers);
			GL20.glUseProgram(prevProgram);
			GL13.glActiveTexture(GL13.GL_TEXTURE1);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex1);
			GL13.glActiveTexture(GL13.GL_TEXTURE0);
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex0);
			GL13.glActiveTexture(prevActive);
			GL30.glBindVertexArray(prevVao);
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArray);
			if (blend) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
			RenderSystem.defaultBlendFunc();
			if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
			if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
			RenderSystem.depthMask(depthMask);
		}
	}

	@Override
	public void close() {
		if (arena != 0) GL15.glDeleteBuffers(arena);
		if (vao != 0) GL30.glDeleteVertexArrays(vao);
		if (spriteTex != 0) GL11.glDeleteTextures(spriteTex);
		for (int p : programs) if (p != 0) GL20.glDeleteProgram(p);
		arena = vao = spriteTex = 0;
	}
}
