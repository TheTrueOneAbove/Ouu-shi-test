package dev.farview.ingest;

import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Thread-safe copy of a chunk's block and biome palettes. Taken on the client thread (cheap: palette
 * copies), processed on a worker.
 */
public final class ChunkSnapshot {
	public final int chunkX, chunkZ;
	public final int minSectionY;
	/** Null entries are all-air sections. */
	public final PalettedContainer<BlockState>[] blocks;
	public final PalettedContainerRO<Holder<Biome>>[] biomes;
	/** Block light per section, copied from the light engine (null = unknown / dark). Works with any light engine
	 *  that answers the vanilla light-layer interface, including ScalableLux and Starlight. */
	public final DataLayer[] blockLight;
	/** Capture block light from the level's light engine (config: LOD lighting). */
	public static volatile boolean captureLight = true;

	@SuppressWarnings("unchecked")
	private ChunkSnapshot(int cx, int cz, int minSectionY, int n) {
		this.chunkX = cx;
		this.chunkZ = cz;
		this.minSectionY = minSectionY;
		this.blocks = new PalettedContainer[n];
		this.biomes = new PalettedContainerRO[n];
		this.blockLight = new DataLayer[n];
	}

	public static ChunkSnapshot of(LevelChunk chunk) {
		LevelChunkSection[] sections = chunk.getSections();
		ChunkSnapshot s = new ChunkSnapshot(chunk.getPos().x, chunk.getPos().z, chunk.getMinSection(), sections.length);
		boolean any = false;
		net.minecraft.world.level.lighting.LayerLightEventListener lights = null;
		if (captureLight) {
			try { lights = chunk.getLevel().getLightEngine().getLayerListener(LightLayer.BLOCK); } catch (Throwable ignored) {}
		}
		// Light engines (e.g. Scalable Lux) can hand back block light with no source at chunk load: only keep it
		// next to a section that really holds a light source (light from a neighbouring chunk's torch is lost).
		boolean[] emits = new boolean[sections.length];
		if (lights != null) {
			for (int i = 0; i < sections.length; i++) {
				LevelChunkSection sec = sections[i];
				emits[i] = sec != null && !sec.hasOnlyAir() && sec.getStates().maybeHas(st -> st.getLightEmission() > 0);
			}
		}
		for (int i = 0; i < sections.length; i++) {
			LevelChunkSection sec = sections[i];
			if (sec == null) continue;
			var bio = sec.getBiomes();
			s.biomes[i] = bio instanceof PalettedContainer<Holder<Biome>> pc ? pc.copy() : bio;
			if (sec.hasOnlyAir()) continue;
			s.blocks[i] = sec.getStates().copy();
			boolean nearLight = emits[i] || (i > 0 && emits[i - 1]) || (i + 1 < emits.length && emits[i + 1]);
			if (lights != null && nearLight) {
				try {
					DataLayer dl = lights.getDataLayerData(SectionPos.of(s.chunkX, s.minSectionY + i, s.chunkZ));
					if (dl != null && !dl.isEmpty()) s.blockLight[i] = dl.copy();
				} catch (Throwable ignored) {}
			}
			any = true;
		}
		return any ? s : null;
	}

	/** Block light (0-15) at a position inside this chunk. */
	public int blockLightAt(int x, int y, int z) {
		int si = (y >> 4) - minSectionY;
		if (si < 0 || si >= blockLight.length) return 0;
		DataLayer d = blockLight[si];
		return d == null ? 0 : d.get(x, y & 15, z);
	}

	public int minY() {
		return minSectionY << 4;
	}

	public Holder<Biome> biome(int x, int y, int z) {
		int si = (y >> 4) - minSectionY;
		if (si < 0) si = 0;
		if (si >= biomes.length) si = biomes.length - 1;
		for (int i = si; i >= 0; i--) {
			PalettedContainerRO<Holder<Biome>> b = biomes[i];
			if (b != null) return b.get(x >> 2, i == si ? (y & 15) >> 2 : 3, z >> 2);
		}
		return null;
	}
}
