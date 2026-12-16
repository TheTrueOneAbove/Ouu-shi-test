Vantage 0.2.0. **Not yet tested in-game.**

**Jars**
- `vantage-0.2.0+mc26.3.jar`: Fabric 26.3
- `vantage-0.2.0+mc26.2.jar`: Fabric 26.2
- `Vantage-forge-1.20.1-0.2.0.jar`: Forge 1.20.1 (Embeddium/Oculus aware)

**What's new since 0.1.0**
- **Real trees.** Trees are grown with the game's own tree shapes for each biome.
- **Device Preset.** Potato, Low-end, Mid-range and High-end set threads, memory, upload speed, FPS protection and quality in one go.
- **Far terrain generates much faster on 26.3.** A far area went from about 13.6 s to about 90 ms, and is sampled twice as densely. Average error at the farthest level is 3.5 blocks.
- **Memory.**
  - Unuploaded meshes are capped.
  - GPU memory on phones is sized to what is drawn.
  - LOD data never takes more than a quarter of the Java heap.
  - Settings changes no longer reopen the world.
- **LODs stay put.**
  - Saved LODs are kept when settings change.
  - Saved LODs load even when memory is low.
  - Failed saves are retried.
  - Turning around no longer leaves holes.
- **Water under shader packs** is no longer see-through. The new Shader Pack Water setting brings back the pack's water.
- **No phantom glow at night.** Block light is only kept next to real light sources.
- A memory report is written to the log every 60 s.
