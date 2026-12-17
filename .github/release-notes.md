## Vantage 0.3.4

Not tested in-game: built and unit-checked only.

- **Holes / sky gaps near you:** a loaded chunk now hides its LOD only once vanilla (or Sodium/Embeddium) has actually built it; rechecked every 0.5 s.
- **Dark lines on terrain steps:** the wall contact shadow fades out when a step is only 1-2 pixels tall.
- **Biome colour edges:** grass, foliage and water tint is blended over nearby biomes, so borders fade instead of switching hard.
- **FPS dropping over time:** resending a chunk you already have (walking back) no longer remeshes it and its neighbours at every level; propagation stops at the first level that did not change.
- `/vantage stats` shows the draw path and the arena's free-gap count.

Known: blending inside client-loaded chunks stops at the chunk edge; the far ceiling path still switches biome colours hard.
