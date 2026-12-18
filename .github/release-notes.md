## Vantage 3.4.2-vantage.5: SeedGen works with Vantage, faster far-LOD generation

Vantage is a fork of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) 3.4.1 (LGPL v3; all credit for the LOD engine to the DH team). Remove any older Vantage jar and any real Distant Horizons jar first.

- **The Distant Horizons SeedGen addon now works with Vantage.** SeedGen is All Rights Reserved, so it is not bundled: install it yourself from Modrinth next to Vantage. Before this release it loaded but could not hook into Vantage's generator, and it filled the log with errors. Vantage now keeps the DH internals SeedGen needs.
  - In the automated test it generated LODs at 57 chunks/sec on 26.3 and 14 on 26.2.
  - It still turns off 5 of its own extras on Vantage, including its stand-in terrain and longer LOD distance, because Vantage changed those DH methods. Its main terrain generation runs.
- **Faster far LODs from Vantage's own seed generator:** at detail 3 and up, it samples 1 column in 16 instead of 1 in 4 and fills in the rest. Near LODs are unchanged.
- **DH bug fix:** underwater spike smoothing never cleared its neighbour list between columns. That skewed the median, which could leave pits or flatten real dips.

**Tested** by the automated run (software GL, Linux) on 26.3, 26.3 with Iris and Bliss, 26.2, and both 26.3 and 26.2 with SeedGen:
- No Vantage errors in any run.
- The seed-noise height check reports 0 wrong of 80,000, including far (detail 3) LODs.

**Not tested:**
- How much faster the far-LOD change is (not measured).
- Phone.
- Forge 1.20.1: it builds, but it was not launched and was not tried with SeedGen.
