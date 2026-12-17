## Vantage 0.3.5

Not tested in-game: built and unit-checked only.

- **GPU memory clean-up:** when LOD memory gets fragmented (more than 32 free gaps), far nodes are moved down into the gaps, GPU-side, about 1 MB per frame. Neighbouring nodes then merge into fewer draws and the buffer stops growing. It backs off for 2 s when nothing can move.
- Watch `/vantage stats`: the free-gap count should drop over time.
- If you see garbled or misplaced LODs, report it: that would mean a bad move.
