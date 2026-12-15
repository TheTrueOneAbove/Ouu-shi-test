Vantage rework: faster, leaner, better-looking LODs. **Not yet tested in-game.**

**Jars**
- `vantage-0.1.0+mc26.3.jar`: Fabric 26.3
- `vantage-0.1.0+mc26.2.jar`: Fabric 26.2
- `Vantage-forge-1.20.1-0.1.0.jar`: Forge 1.20.1 (Embeddium/Oculus aware)

**What's new**
- **Much faster seed generation.** Heights come from the world's real noise, sampled in batches, and match vanilla exactly.
  - 26.3: about 930 ms down to 33 ms per full-detail node.
  - 26.2 and Forge: about 33× faster at 1-block detail.
- **Voxy-style detail.** Detail follows on-screen size. Terrain far above or below you gets coarser, and high-resolution screens get up to 2× more detail.
- **Fewer triangles.** Ground under tree canopies, overhangs and leaf undersides are merged into large quads.
- **No RAM creep.** A new Memory Limit setting frees far, off-screen LODs first, and old world data is released.
- **Better trees.** Ragged canopy edges, stepped spruces and 2×2 giant trunks.
- **Clearer settings.** Four pages: Quality, Look, Seed Generation and Performance.
