## Vantage 3.4.2-vantage.6: a SeedGen option in the World Generator menu

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **New generator plan: SeedGen (fastest).** Find it in the Distant Horizons settings under World Generator > Distant Generator Plan. Like the SeedGen addon, it builds far terrain straight from the world seed, with seed-placed trees. Unlike Surface Only, it skips more height samples from the second LOD ring out (detail 1 and up), which cuts generation work there. It is the default for new installs. **If you already have a config, pick SeedGen in the menu once**: Vantage keeps the plan you chose before.
- SeedGen here is Vantage's own seed-noise generator (LGPL), not the SeedGen addon's code. If you also install the real SeedGen addon (All Rights Reserved, not bundled), it still takes over generation, as in vantage.5.
- Multiplayer: SeedGen is sent to servers as Surface Only, so stock Distant Horizons servers still work.
- Builds: Fabric 26.3, Fabric 26.2, Forge 1.20.1.
