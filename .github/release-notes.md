## Vantage 3.4.2-vantage.1: now built on Distant Horizons

Vantage is now a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Our own engine was too slow, and DH is much faster.

- Remove any older Vantage jar and any real Distant Horizons jar first: this jar uses DH's mod id, so Iris/Oculus shader support for DH works.
- Phones (Android/MobileGlues detected): lighter defaults on first launch: 128-chunk LOD radius, LOW quality, no SSAO, noise or transparency, fewer threads. Settings you already changed are kept.
- Auto-updater off. Fixed a crash on launchers without AWT, and a vanilla 26.3 screenshot bug.

Tested by the automated run (software GL on Linux): Fabric 26.3 plain and with Iris + Bliss, and Fabric 26.2, all build a world, fly, teleport and quit with no errors. Forge 1.20.1 boots to the title screen with all DH mixins applied (no world was loaded). On 26.2 the zoom crosshair depth readout is turned off (vanilla bug there).] Not tested on a phone.
