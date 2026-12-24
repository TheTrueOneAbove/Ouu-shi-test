# Vantage: a fork of Distant Horizons

This folder is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.5.0
by James Seibel and the Distant Horizons team, licensed under the GNU LGPL v3 (`LICENSE.txt`, `LICENSE.LESSER.txt`).
The logos are CC BY-SA 4.0 (`LICENSE-LOGOS.txt`). All credit for the LOD engine goes to them.

Vantage changes (also LGPL v3):
- Seed-only LOD generation plan (`SEED_GEN`, the default) with sparser sampling.
- Hidden LOD faces and empty passes are not sent to the GPU.
- Near LODs refresh alongside new loads; LODs stop at the world border.
- OpenGL ES (MobileGlues) fixes for LODs, fog and fade; compatibility with the SeedGen addon.
- Auto-updater off by default.
- Cloud texture loading no longer crashes when the JDK has no AWT natives.
- Fix for a vanilla 26.3 bug that broke screenshots (`MixinGlCommandEncoder`).
- Scripted in-game test (`VantageAutoTest`, `-Pautotest=true`).

The source must stay public under the LGPL.
