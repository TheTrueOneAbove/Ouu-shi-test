package dev.farview.ingest;

import net.minecraft.core.Holder;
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

	@SuppressWarnings("unchecked")
	private ChunkSnapshot(int cx, int cz, int minSectionY, int n) {
		this.chunkX = cx;
		this.chunkZ = cz;
		this.minSectionY = minSectionY;
		this.blocks = new PalettedContainer[n];
		this.biomes = new PalettedContainerRO[n];
	}

	public static ChunkSnapshot of(LevelChunk chunk) {
		LevelChunkSection[] sections = chunk.getSections();
		ChunkSnapshot s = new ChunkSnapshot(chunk.getPos().x, chunk.getPos().z, chunk.getMinSection(), sections.length);
		boolean any = false;
		for (int i = 0; i < sections.length; i++) {
			LevelChunkSection sec = sections[i];
			if (sec == null) continue;
			var bio = sec.getBiomes();
			s.biomes[i] = bio instanceof PalettedContainer<Holder<Biome>> pc ? pc.copy() : bio;
			if (sec.hasOnlyAir()) continue;
			s.blocks[i] = sec.getStates().copy();
			any = true;
		}
		return any ? s : null;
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
