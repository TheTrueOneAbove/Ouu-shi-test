## Vantage 3.4.2-vantage.9: LOD distance slider unlocked with SeedGen

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **With SeedGen installed, the LOD render distance slider is yours again (up to 65536).** SeedGen was built for stock DH, whose max is 4096, and it pins the distance to 4096 through DH's settings API, which greyed out the slider. Vantage now ignores outside mods for that one setting. Your saved value is used as-is.
- Note: SeedGen's own "extended distance" option no longer changes the LOD distance; set it with the slider.
- Large distances cost memory and generation time, especially on phones.
- Everything from vantage.8 stays: SeedGen's stand-in terrain hooks in, lighter SSAO.
- SeedGen is All Rights Reserved and is not bundled; install it yourself from Modrinth.
- Builds: Fabric 26.3, Fabric 26.2, Forge 1.20.1.
