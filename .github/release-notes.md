## Vantage 3.4.2-vantage.3: LODs past 4096, seed trees, Iris gen fix

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **LOD radius up to 65536 chunks** (about 1M blocks; was 4096). The default stays 256: raise "LOD Chunk Render Distance Radius" yourself. Generation stops at the world border. Above 4096, DH's generator used to stall forever (its render-load wait list grew with the radius and blocked world gen). That is fixed.
- **Seed trees in noise LODs**: trees are placed from the world seed and the biome (forest, jungle, taiga, dark forest, cherry, savanna and others), with that biome's log and leaf blocks. Near LODs get single trees; far LODs get canopy cover. They are approximations: real trees replace them once you visit.
- **Iris / low FPS fix**: at low FPS the render loader held every worker thread while it waited for the render thread, so file IO and world gen never ran (DH showed "World Gen: Paused"). The render loader now leaves one thread free. Seed-noise gen also no longer pauses when the server thread lags.

Tested by the automated run (software GL on Linux, 2 CPU threads): 26.3 plain at radius 16384 generates LODs with no errors; 26.3 with Iris + Bliss now generates LODs (it generated none before), but at 3 FPS, and distant LODs are hard to see through Bliss fog in the screenshots. 26.2 autotested (hint search check: 0 wrong). Forge 1.20.1 builds but was not launched this round. Not tested on a phone or a real GPU. FPS on software GL says nothing about real hardware.
