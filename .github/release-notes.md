Vantage 0.3.3. **Not yet tested in-game.**

**Jars**
- `vantage-0.3.3+mc26.3.jar`: Fabric 26.3
- `vantage-0.3.3+mc26.2.jar`: Fabric 26.2
- `Vantage-forge-1.20.1-0.3.3.jar`: Forge 1.20.1 (Embeddium/Oculus aware)

**New in 0.3.3: Frame Generation (Fabric 26.3 only, experimental)**
- New option **Frame Generation** (Video Settings > Vantage, off by default). After each real frame, Vantage shows one extra frame: the last image turned to where your camera is heading. Turning looks smoother; the HUD stays still.
- It predicts only camera turning. Walking, mobs, the held item and other moving things don't get in-between motion. It works best with VSync on and FPS under half your screen's refresh rate.
- If anything goes wrong it turns itself off for the session and writes a warning to the log.
- Not on 26.2 or Forge (the option does nothing there). **Not tested in-game:** the picture could come out upside down on some drivers, and with VSync on, real FPS is capped at half your refresh rate while it's enabled.

**New in 0.3.2: fixes**
- **Fixed: LODs stopped saving after `/vantage purge`.** A purge during background upkeep could leave upkeep stuck, so the world never saved or freed memory again until you restarted.
- **Fixed:** changing the Vertical Quality setting while LODs were building could, rarely, mesh a node with the wrong layer count.
- Removed unused generator code.

**New in 0.3.1**
- **LOD distance up to the world border.** The LOD Render Distance slider now goes to 4096 chunks; its top setting reads "World Border". LODs never go past the border (with "Limit to World Border" on). On a vanilla-size border they stop at 4096 chunks. `/vantage distance` takes 16-4096. Very far distances cost memory and generation time, especially on phones.
- **LOD Fog option** (replaces "Extend Fog to LOD Edge"). On: distance fog over the far LODs, starting at **Fog Start** (default 80% of the LOD distance). Off: no distance fog. The game's fog is always moved to the LOD edge now, so it can no longer hide LODs. Shader packs draw their own fog.
- All commands are `/vantage ...` (docs that still said `/farview` are fixed).
- **Faster with shader packs.** The LOD shadow pass now draws only the LODs inside the pack's shadow area. It used to draw every LOD out to the full distance, which doubled the LOD draw calls with BSL, Bliss and similar packs.
- **Less stutter while LODs load.** The LOD list is rebuilt at most every 100 ms for incoming data (moving and setting changes still update at once). The loaded-chunk scan only reruns when you cross a chunk or chunks load. The upload queue sorts faster.

**New in 0.3.0: real trees, DH-style**
- **LOD trees now stand exactly where the real world has them.** Vantage runs the game's own tree step (vanilla's seeds, tree features, survival and biome checks) on its generated ground, like Distant Horizons does. Unlike DH, it skips the rest of chunk generation. No more guessed forests on plains or in places with no trees. Modded tree features work too; any that fail are skipped.
- **Far LODs (beyond ~256 blocks) use 40-60% fewer quads.** They no longer draw guessed canopy blocks; their ground is tinted with the forest's leaf colour instead. You will see an edge where 3D trees stop. Near LODs have about the same quad count as 0.2.3.
- Each chunk's trees are worked out once and reused by every LOD level.
- **Old generated LODs are remade once.** Real-chunk LODs are kept.

**Fixes in 0.2.3**
- **Jungles and forests at vanilla density.** Trees whose trunk would stand inside another tree's crown are skipped, as vanilla does. Jungle went from 49 trees with 17 giants per chunk to 10 trees with 3.4 giants.
- **LOD trees no longer swamp-dark.** Tree sides were lit like deep shade; they now get near-full daylight.
- **Old generated LODs are remade once** with the new trees. Real-chunk LODs are kept.
- **Holes inside your render distance:** chunks the game never loaded are now filled with LODs instead of being left empty.
- **Shader pack water:** the LOD sea floor reaches full deep blue about 6 blocks down, so it looks less see-through under BSL.
- **Stutter diagnosis:** `/vantage stats` and the log now show the worst LOD frame of the last minute and where its time went.

**Fixes in 0.2.2**
- **No more terrain from other worlds.** LODs were saved per world *name*, so every world called "New World" shared one LOD folder. Mountains from an old world showed up in a new one. LODs are now saved per name and seed. Old `farview/sp_<name>` folders are no longer used and can be deleted.

**Fixes in 0.2.1**
- **Adaptive Quality with shader packs.** It no longer chases a frame rate the shader pack sets. With a pack it only reacts to the LOD quad count. It never goes below half detail, so near LODs stay fine.
- **Trees at a distance.** Wider LOD columns only show tree blocks that fill enough of the column. 1-block trunks and spruce tips no longer become 4-block-wide pillars, and stacked trees on slopes no longer merge into towers.
- **Shader pack water is back** (Fabric 26.3, on by default). LOD water uses the pack's water shader again. The sea floor under it is tinted by depth, so it doesn't look see-through. Turn Shader Pack Water off for the plain LOD water.

Everything from 0.2.0 is included (real trees, device presets, faster far generation, memory fixes, saved LODs kept).
