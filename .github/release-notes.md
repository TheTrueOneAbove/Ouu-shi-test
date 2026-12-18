## Vantage 3.4.2-vantage.2: fast seed-noise LODs

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **Settings reset once** to stock DH 3.4.1 values (the phone defaults are gone). Your DH settings go back to default on first launch.
- **Seed-noise LODs by default** (generator mode SURFACE_ONLY): far terrain is built straight from the world's seed noise, with no full chunk generation, so it is much lighter on the CPU. Noise LODs have no trees or structures until you visit the area. Change "Distant Generator Mode" back if you want them.
- **2-3x faster seed-noise surface search**: each column starts from its neighbour's height instead of the top of the world. Checked column by column against the old method: 0 differences in 60,000 columns.
- **World border**: no LODs are generated outside the world border, so a server map with a small border stops there. If the border later grows, areas that were outside it stay empty until DH regenerates them. Max LOD radius stays 4096 chunks (about 65,000 blocks). Going higher stopped DH's generator, so the vanilla 30M border is not reached.
- On multiplayer servers without DH, the client generates nothing (same as DH).

Tested by the automated run (software GL on Linux): Fabric 26.3 and 26.2 build a world, fly, teleport and quit with no errors. 26.3 with Iris + Bliss renders LODs with no errors, but on software GL (3 FPS) DH never queued new LOD generation in the test window. This was the same with the old generator mode, so it is not new in this version, but it has not been checked on a real GPU. Forge 1.20.1 boots to loading with no errors (no world loaded). The border check passed with no errors but was not checked visually. The FPS step was dropped (quality stays stock), and FPS was not compared with vantage.1. Not tested on a phone; FPS numbers on software GL say nothing about real GPUs.
