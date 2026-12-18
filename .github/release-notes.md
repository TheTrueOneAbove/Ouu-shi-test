## Vantage 3.4.2-vantage.7: OpenGL fog fix, faster SeedGen with structures

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **Fog on OpenGL fixed.** The fog, far-fade and TAA passes made their textures in a format that mobile OpenGL ES (MobileGlues and similar) cannot create, so LOD fog was never drawn there. Vulkan was not affected. They now use a format every GL version accepts. The log line `Vantage fog FBO status` shows whether the fog buffer was created.
- **SeedGen is much faster.** It now samples heights every 4th block at every detail level, fills the columns between by interpolation, and reuses biome lookups. In our test world, generation went from about 3–5 to about 80–120 chunks per second (desktop CPU; phones will be slower). Because of the interpolation, the nearest LOD ring is a little smoother than real terrain.
- **SeedGen places structures.** Villages and pillager outposts appear as simple stand-in shapes at their real seed coordinates. The seed-placed trees are still there.
- **Existing configs switch to SeedGen once.** If your plan was Surface Only or Surface Then Chunks, it becomes SeedGen the first time you load a world. You can change it back in World Generator > Distant Generator Plan, and it stays changed.
- SeedGen here is Vantage's own clean-room generator (LGPL), not the SeedGen addon's code. If the real addon (All Rights Reserved, not bundled) is installed, it still takes over generation.
- Builds: Fabric 26.3, Fabric 26.2, Forge 1.20.1.
