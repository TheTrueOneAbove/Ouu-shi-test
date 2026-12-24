## Vantage 3.4.2-vantage.12: less work per frame, same picture

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **LOD faces that point away from you are no longer sent to the GPU.** In our test world that was about 40% of all solid LOD faces. It works with and without shaders; shadows and water are left as they were.
- **Sections with nothing to draw in a pass are skipped** (for example, land with no water during the water pass).
- Same picture: with shaders off, old and new screenshots of the same spot had 0 changed pixels in 3 views. With shaders on (Bliss), the difference was no bigger than between two identical shots.
- How much FPS you gain depends on your device. We only have software rendering: about 6 to 7-8 FPS looking from above without shaders, no visible change with shaders. If your shader pack's own effects are the bottleneck, expect little. Not yet tested on a phone.
- Still included from vantage.11: **Nearby LODs no longer stay stuck as huge flat slabs.** Terrain you approach starts as a stretched copy of its low-detail version. The sharp version was often ready, but refreshes always waited behind every new LOD load, so while flying or after a teleport the slabs stayed. Nearby refreshes now take turns with new loads. Most visible with shaders on, because LODs then draw closer to you, and with SeedGen off.
- In our test (teleport into far terrain, 100 s): 20 nearby sections still slabs before, 0 now. Slabs can still show briefly right after you arrive. Tested with software rendering; not yet tested on a phone.
- Still included from vantage.10: **The Forge 1.20.1 jar no longer crashes at launch** (`NoSuchFileException: /META-INF/versions`). It was marked multi-release, which Forge's jar loader can't handle once the remapper strips that folder. Every earlier Forge build had this bug.
- Still included from vantage.9: **With SeedGen installed, the LOD render distance slider is yours again (up to 65536).** SeedGen was built for stock DH, whose max is 4096, and it pins the distance to 4096 through DH's settings API, which greyed out the slider. Vantage now ignores outside mods for that one setting. Your saved value is used as-is.
- Note: SeedGen's own "extended distance" option no longer changes the LOD distance; set it with the slider.
- Large distances cost memory and generation time, especially on phones.
- Everything from vantage.8 stays: SeedGen's stand-in terrain hooks in, lighter SSAO.
- SeedGen is All Rights Reserved and is not bundled; install it yourself from Modrinth.
- Builds: Fabric 26.3, Fabric 26.2, Forge 1.20.1.
