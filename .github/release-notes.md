## Vantage 0.3.6

Not tested in-game: built and type-checked only.

Forge 1.20.1 fixes (found by Gemini's Forge audit, confirmed by Claude):
- **LOD ring spacing:** Forge now uses the same adaptive ring distances as Fabric, so rings no longer overlap or pop at the wrong distance.
- **Fog:** if your LOD distance is shorter than vanilla render distance, Forge now keeps vanilla fog instead of pulling it closer.

Fabric 26.2/26.3: no code changes since 0.3.5.
