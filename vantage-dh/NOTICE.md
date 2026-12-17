# Vantage: a fork of Distant Horizons

This folder is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1
by James Seibel and the Distant Horizons team, licensed under the GNU LGPL v3 (`LICENSE.txt`, `LICENSE.LESSER.txt`).
The logos are CC BY-SA 4.0 (`LICENSE-LOGOS.txt`). All credit for the LOD engine goes to them.

Vantage changes (also LGPL v3):
- Phone defaults (Android/MobileGlues detection in `core/config/VantagePhone.java`): smaller LOD radius, LOW quality, no SSAO, noise or transparency, fewer threads.
- Auto-updater off by default.
- Cloud texture loading no longer crashes when the JDK has no AWT natives.
- Fix for a vanilla 26.3 bug that broke screenshots (`MixinGlCommandEncoder`).
- Scripted in-game test (`VantageAutoTest`, `-Pautotest=true`).

The source must stay public under the LGPL.
