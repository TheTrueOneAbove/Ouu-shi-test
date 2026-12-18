## Vantage 3.4.2-vantage.8: the SeedGen addon now hooks in, lighter SSAO

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **The SeedGen addon (Modrinth) now fully hooks in.** SeedGen 0.9.1 was built for DH 3.3.3. Its stand-in terrain mixin (what draws the quick terrain far away) targets two DH methods by their 3.3.3 signatures, and Vantage had changed both, so SeedGen silently left it out and you only saw surface, then chunks. Both signatures are back in their 3.3.3 shape; Vantage's extra data goes through a side channel instead. To check: the game log lists the SeedGen parts it leaves out (`SeedGen: leaving out ...`); `StandInTerrainMixin` is no longer in that list.
- Two SeedGen extras (`ExtendedLodBlazeUniform`, `ExtendedLodStamp`) are still skipped: they target methods that upstream DH changed in 3.4, not Vantage. SeedGen skips them on its own; generation and stand-in terrain still work.
- **Lighter SSAO, same look.** The ambient-occlusion blur now works out its spatial weights once per pixel instead of once per sample (20 fewer `exp()` calls per pixel at the default blur). The output is identical.
- If an old world still shows the old LODs, delete the Distant Horizons database in that world's folder so it regenerates.
- SeedGen is All Rights Reserved and is not bundled; install it yourself from Modrinth.
- Builds: Fabric 26.3, Fabric 26.2, Forge 1.20.1.
