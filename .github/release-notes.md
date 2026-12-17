## Vantage 0.3.8

First release tested in-game by an automated run (software GL on Linux): Fabric 26.3, Fabric 26.2 and Forge 1.20.1 boot, build a world, fly, teleport and quit with no Vantage errors. Not tested on phones, with Iris or with shader packs.

- Fix: after a teleport or fast flight, a band of missing terrain between your chunks and the far LOD. Workers were still busy generating the area you left; queued work nobody looks at for 5 s is now dropped, so the new area loads first.
- New: scripted autotest (`tools/autotest.sh`, Forge CI job) used before every release.
