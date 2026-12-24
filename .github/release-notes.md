## Vantage 3.5.1-vantage.13: now on Distant Horizons 3.5.0, faster LOD generation

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.5.0 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **Everything from Distant Horizons 3.5.0**, released 24 December: tree shapes, villages and other structures in LODs, correct ground blocks, better zooming, LOD distance up to 2 million chunks, and about 66% less LOD video memory (DH's number).
- **That memory saving is for PC without shaders for now.** With shaders on it needs an Iris update.
- **LODs are made faster.** Processor time per section in our test world: about 40 ms instead of 82 ms close up, and about 150 ms instead of 870 ms for the farthest ones we measured (few samples there). Heights are as accurate as before.
- Trees in LODs use the right shapes but approximate positions. For real positions set the generator plan to `SURFACE_ONLY`; close-up sections then take 3 to 4 times as long to make.
- All Vantage changes are kept: hidden faces are not sent to the GPU, nearby LODs refresh first, LODs stop at the world border, SeedGen can't lock the distance slider.
- **Phones:** DH's new memory format needs textures that OpenGL ES doesn't guarantee, so on Android Vantage uses the older LOD format. On PC the two formats look almost the same (grass and flowers sit slightly differently). The log line `Vantage LOD format` says which one is used; `-Dvantage.lodFormat=old` or `new` as a Java argument overrides it.
- With shaders, or on a phone, LODs stop at 65536 chunks even if the slider is higher.
- Two problems fixed that we found by reading the code, not by seeing them happen: with 3.5.0's new load order, our world border limit could leave LODs at the border blurry, and very large distances could stop loading with shaders on.
- Shader packs without Distant Horizons support show no LODs. vantage.12 was the same.
- Your worlds and settings are kept. LODs already saved keep their old look; only new ones get the new trees and structures.
- SeedGen 0.9.1 still loads and runs with this version. Its own detail-limit change is skipped because DH 3.5.0 already raised that limit.
- Tested with software rendering only. Not yet tested on a phone. The Forge jar ran on a Forge 1.20.1 server and generated LODs there, but was not played as a client.
- Still included from vantage.12: hidden LOD faces and empty passes are not sent to the GPU, with the same picture.
- Still included from vantage.11: **Nearby LODs no longer stay stuck as huge flat slabs.** Terrain you approach starts as a stretched copy of its low-detail version. The sharp version was often ready, but refreshes always waited behind every new LOD load, so while flying or after a teleport the slabs stayed. Nearby refreshes now take turns with new loads. Most visible with shaders on, because LODs then draw closer to you, and with SeedGen off.
- In our test (teleport into far terrain, 100 s): 20 nearby sections still slabs before, 0 now. Slabs can still show right after you arrive; on our slow test setup (about 5 FPS) the last ones took over a minute to go. Tested with software rendering; not yet tested on a phone.
- Still included from vantage.10: **The Forge 1.20.1 jar no longer crashes at launch** (`NoSuchFileException: /META-INF/versions`). It was marked multi-release, which Forge's jar loader can't handle once the remapper strips that folder. Every earlier Forge build had this bug.
- Still included from vantage.9: **With SeedGen installed, the LOD render distance slider is yours again.** SeedGen was built for stock DH, whose max is 4096, and it pins the distance to 4096 through DH's settings API, which greyed out the slider. Vantage now ignores outside mods for that one setting. Your saved value is used as-is.
- Note: SeedGen's own "extended distance" option no longer changes the LOD distance; set it with the slider.
- Large distances cost memory and generation time, especially on phones.
- Everything from vantage.8 stays: SeedGen's stand-in terrain hooks in, lighter SSAO.
- SeedGen is All Rights Reserved and is not bundled; install it yourself from Modrinth.
- Builds: Fabric 26.3, Fabric 26.2, Forge 1.20.1.
