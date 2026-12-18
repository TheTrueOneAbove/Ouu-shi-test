## Vantage 3.4.2-vantage.4: LODs visible on phone, shader-toggle crash fix

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **LODs now draw on MobileGlues (phone)**: the "Rendering Engine" AUTO setting now picks DH's OpenGL engine whenever Minecraft itself runs on OpenGL. Before, AUTO picked Blaze3D on 26.x, and MobileGlues' DH fixes only cover the OpenGL path, so nothing was drawn.
- **Shader toggle crash**: turning on BSL/Bliss no longer swaps the LOD engine from Blaze3D to OpenGL mid-game (that swap came right before the Adreno crash in the log). DH now starts on OpenGL, the path Iris uses.
- **Config no longer wiped**: Vantage's config version is back to stock DH (6), so launcher-written DH settings are kept.

Tested by the automated run (software GL on Linux): 26.3 plain and 26.3 with Iris + Bliss both bind the OpenGL engine and draw LODs, with no engine swap; 26.2 autotested. Turning Bliss on mid-game (K key) was also tested: the engine swaps to Iris cleanly and LODs keep drawing. Not tested on a phone or Adreno: the crash fix is reasoned from your log. Forge 1.20.1 builds but was not launched.
