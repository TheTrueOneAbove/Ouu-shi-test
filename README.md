# Vantage

A level-of-detail (LOD) terrain mod for **Minecraft 26.2 and 26.3** (Fabric, client side). It draws
simplified terrain far past the vanilla render distance (up to 4096 chunks, or the world border), on PC and on Android
launchers such as DroidBridge. It is tuned for the **Snapdragon 8 Elite (Galaxy S25)**.

It works with both the **OpenGL and Vulkan** backends. Vantage only uses Minecraft's own GPU API, so
whichever backend you pick in the video settings, the mod's LODs use it too.

## Install

1. Install Fabric Loader (0.19.5 or newer) and Fabric API for your game version.
2. Drop the matching jar into `mods/`:
   - `vantage-<version>+mc26.3.jar` for 26.3
   - `vantage-<version>+mc26.2.jar` for 26.2
3. Java 25 is required (the same as the game itself).

Do not run Vantage alongside Distant Horizons or Voxy; they draw the same thing. For shader packs, add
Iris (26.3); see below.

### Compatibility

Vantage hooks the *call* that draws opaque terrain, not the vanilla terrain renderer itself. That means
it also works when **Sodium** (or another mod) replaces the terrain renderer. Its fog change runs before
Sodium reads the fog, so real chunks and LODs blend the same way. The hooks were checked against
Sodium 0.9.4's source. The other mods in a typical mobile pack (Lithium, ImmediatelyFast, ModernFix,
FerriteCore, EntityCulling, MoreCulling, BadOptimizations, ScalableLux, Mod Menu) don't touch the
code Vantage hooks.

### Shader packs (Iris)

On **26.3**, Vantage works with **Iris 1.12.1** (tested against its API and source, not yet in-game). While a
shader pack is on, Vantage hands its LODs to the pack's own terrain and water programs through Iris's
public API (`assignPipeline`), so LODs get the pack's lighting and colours. This is the same
mechanism Iris offers every mod.

- With a pack on, LOD faces use the game's real block textures too (one tile per column, so more quads than
  without a pack), including the animated water texture, and the pack's water id. Near leaves stay flat.
- LOD geometry is converted to the standard terrain vertex layout while a pack is active, about 13× larger
  per quad. Vantage rebuilds the LODs automatically when you turn a pack on or off, and lets them use up to
  3× the normal GPU memory cap.
- How good it looks depends on the pack. Packs built for Distant Horizons or Voxy use those mods' own
  dedicated programs (`dh_terrain`, Voxy's patches), which Vantage cannot provide. Many packs also fade
  everything out at the vanilla render distance (`far`), which can hide distant LODs.
- LODs cast shadows into the pack's shadow map (through Iris' shadow callback and the pack's own shadow
  program). Only LODs outside the real chunks are drawn there, so there is no double shadowing; they are
  limited to what is in view, and water casts none. Turn it off with **LOD Shadows** (Look page) if it
  costs too much FPS.
- LOD water is drawn in the shader pack's water (translucent) phase and carries the pack's own water id
  (from its `block.properties`), so the pack's water shader (waves, reflections) applies to it. (Drawing it in the opaque phase is what caused the `no attachment group for terrain_translucent`
  crash in earlier builds.)
- Iris only supports the OpenGL backend, so this mode is OpenGL only.
- On 26.2, LODs are drawn as normal and are not shader-pack aware.

## Device Preset

**Device Preset** (top of the Quality page) sets threads, memory, upload speed, FPS protection and the default quality in one go:

| Preset | Threads | LOD RAM / GPU | Upload per frame | Workers pause above | Default quality |
|---|---|---|---|---|---|
| Potato | 1 | 96 MB | 256 KB | 30 ms frames | Lowest |
| Low-end | 2 | 160 MB | 512 KB | 24 ms frames | Low |
| Mid-range | 2 | 320 MB | 1 MB | 18 ms frames | Medium |
| High-end | 3–8 | 1 GB | 4 MB | 12 ms frames | High |
| Auto | detected from your hardware | | | | |

LOD data never takes more than a quarter of the Java heap, and generation pauses while the heap is over 80% full.
Changing settings no longer reopens the world, and saved LODs are kept: only a change to the block list (mods added
or removed) rebuilds them.

## LOD Quality (the master scale)

One setting, **LOD Quality**, picks how much detail LODs get. Every step is strictly more detail (and cost):

| LOD Quality | LOD distance | Full-detail radius | Vertical quality | Drop-off | Finest block | Terrain sampling | Triangle budget |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Lowest | 48 chunks | 112 blocks | Low | Lowest | 4 | every 8 blocks | x0.5 |
| Low | 96 chunks | 224 blocks | Low | Low | 2 | every 4 blocks near | x0.75 |
| Medium (balanced view and FPS) | 160 chunks | 384 blocks | Medium | Medium | 1 | every 2 blocks near | x1 |
| High (really good viewing) | 256 chunks | 640 blocks | High | High | 1 | 1-2 blocks | x1.6 |
| 5090 (very strong PCs) | 512 chunks | 1280 blocks | Extreme | Extreme | 1 | every block out to 4-block columns | x3.2 |

Phones and weaker devices cap the reach and detail of each level so a high setting cannot melt them; the default
is Medium on Snapdragon 8 Elite, Low / Lowest on weaker phones and High on PC. Changing an individual setting
afterwards overrides that part; picking LOD Quality again resets them. `/vantage quality <lowest|low|medium|high|rtx_5090>`
does the same from chat.

## LOD lighting

LODs react to light. Block light from the real light engine is captured when a chunk is loaded and saved
(and again when it unloads, so torches you place show up once you walk away): lit terrain glows warm in the
dark, and torches, lanterns, campfires, candles, lava and glowstone stay visible from far away as small glowing
blocks. The light is read through the vanilla light-engine interface, so it works with Scalable Lux and Starlight.
Toggle: **LOD Lighting** (`lodLighting`).

## Detail settings (like Distant Horizons)

Each of these follows LOD Quality until you change it.

- **Vertical quality:** how many separate layers each LOD column keeps (overhangs, caves, floating islands):
  Heightmap (surface only), Low (4), Medium (8), High (12), Extreme (20), Pixel art (32 at every distance).
  Coarser levels keep fewer, except Pixel art. The full detail is always stored, and this is applied when
  meshing, so changing it never needs a regeneration. Heightmap still keeps water separate from the
  sea floor, so water stays see-through.
- **Detail drop-off:** how fast detail falls off with distance: Lowest, Low, Medium, High, Extreme. Each
  coarser level starts 1.5×, 1.75×, 2×, 2.4× or 2.9× further out than the one before it.
- **Horizontal resolution:** the finest LOD detail: one column per 1, 2, 4, 8 or 16 blocks. LOD levels
  are powers of two, so there is 4 rather than 5 blocks.

Switching between detail levels uses a small margin (a node splits at the threshold and merges back
15% further out), so terrain does not pop back and forth as you walk along the boundary.

## Zoom

While you zoom in (Zoomify, OptiFine-style zoom, or anything that narrows the FOV), LOD detail goes up by the
same factor, like Distant Horizons: the terrain you are looking at gets finer LODs, and areas outside the view
cone stay coarse so nothing is wasted. It follows the game's real FOV, so it works with any zoom mod that
changes it. Turn it off with **Zoom Detail Boost**.

## LOD quality

Terrain you have not visited is generated from the world generator's height function; LOD Quality sets how closely it is sampled (see the table). Saved LODs are kept when you raise it; new terrain uses the new setting. Terrain you have loaded in the real world is always exact.

## Looks

- **Shading:** every side of the terrain gets its own brightness like vanilla blocks, plus sky light,
  block light and day/night. The sides of trunks and cliffs are lit by the open air in front of them, so
  they don't turn black. There is also a soft one-block shadow where walls meet the ground.
- **Real block textures:** LODs are drawn with the game's own block textures, straight from the block
  atlas (your resource pack included), one tile per block, like Voxy, so distant terrain looks like normal
  chunks. Grass, leaves and water get their biome colours. Leaves show their cut-outs as a dark canopy, like
  Fast leaves. Water uses the real animated water texture and its own transparency. Once a block is only a
  pixel or two on screen, it fades to the texture's average colour, so far terrain never shimmers (sooner
  when Mipmap Levels is 0). Blocks with no known texture (some modded ones) get a procedural per-block
  tone instead.
- **Transparent water:** LOD water is drawn see-through, after the solid LODs, so sea floors, shores and
  underwater cliffs show through, like Voxy and Distant Horizons. The opacity can be adjusted. The sea
  floor is meshed with the same greedy merging as land, and water faces are only made where water meets
  air, so oceans stay cheap.
- **Water colour:** LOD water uses the real water texture's colour and transparency (from your resource
  pack) times the biome water colour, like vanilla. It is drawn just before the real water, so the two
  blend. Generated sea floors get darker with depth, like real ones.
- **No flicker:** the block texture is computed from whole-block positions on each face with full
  precision, and it fades out before blocks get smaller than a pixel.

## Settings menu

Open it any of these ways:

- **Mod Menu** → Vantage → Config button
- The **"Vantage..." button** in the top-left corner of the Options screen (handy on phones)

The menu is laid out like Distant Horizons': tabs on top, a scrolling list with each option's name on the
left and its control on the right (mouse wheel to scroll), and a description of the hovered option at the bottom.

- **Quality:** LOD quality (Lowest / Low / Medium / High / 5090), LODs on/off, LOD render distance, drop-off distance, horizontal quality (drop-off speed), max
  horizontal resolution, vertical quality, zoom detail boost
- **Look:** block textures, ambient occlusion, transparent water, water opacity, LOD shadows, fog, zoom detail
- **Seed Generation:** LOD lighting, skip thin blocks, fetch server seed, world border limit, trees (grown with the game's own tree shapes), cave culling
- **Performance:** worker threads, upload per frame, GPU memory cap, memory (RAM) limit, pause threshold,
  adaptive quality, target FPS, GPU multi-draw

Every slider has an **Auto** position that picks the best value for your device. **Done** saves and
applies the changes immediately, and **Cancel** throws them away.

## How it works

- **Data:** the world is stored as columns of vertical segments, each packed into one `long` (top,
  bottom, colour, light, material). Nodes are 32×32 columns. Each LOD level doubles the column width,
  across 9 levels (1 block up to 256 blocks per column).
- **Fast generator:** for land you have never visited, LODs come straight from the world generator's
  height and biome functions. Heights are sampled on a sparse grid and interpolated, and surface blocks
  and tree canopies are picked per biome. No chunks are generated, so it is much faster than generating
  chunks. It runs on background threads at low priority and backs off when frame time rises.
  (Singleplayer only; on servers, LODs build from the chunks you receive.)
- **Real terrain:** every chunk the client loads, or unloads after you edit it, is turned into columns.
  Those columns replace generated data, and changes propagate up to all coarser levels.
- **Storage:** compressed region files under `.minecraft/farview/<world>/<dimension>/`, so revisiting a
  world is instant. LODs saved by older Vantage builds are rebuilt once (the format changed). Stored LODs
  refer to blocks by registry id for their textures; if your block list changes (mods added or removed),
  that dimension's LODs are rebuilt automatically.
- **Meshing:** a greedy mesher merges flat tops into big rectangles. Hidden side faces are dropped, and
  short skirts hide cracks between levels. Underground air pockets are filled so caves cost no
  triangles. Meshing takes about 0.15 ms per node per thread.
- **Rendering:** each quad is one 16-byte instance, expanded to 4 corners in the vertex shader. There
  is no index buffer, and the vertex data is about 4× smaller than plain vertices. All geometry lives in
  one GPU buffer. Nodes are culled against the view frustum, and faces pointing away from the camera
  are skipped per node. Draws go nearest-first so early-Z / Adreno LRZ can reject hidden pixels, and
  all nodes go out in a few **indirect multi-draws** when the device supports them. LODs draw inside the
  game's own opaque terrain pass (26.3), so no extra render pass is needed. Inside the vanilla render
  distance, LOD pixels are discarded wherever real chunks are drawn.
- **Fog and far plane:** both are pushed out to the LOD distance. Water, lava, blindness and Nether
  fog stay as they are.

## Commands

| Command | What it does |
| --- | --- |
| `/vantage` or `/vantage stats` | Device profile, GPU memory, nodes drawn, draw calls, generator speed |
| `/vantage distance <chunks>` | Set the LOD distance (16–4096; 4096 = up to the world border) |
| `/vantage autogen` | Turn auto-generation on or off |
| `/vantage seed <seed>` / `/vantage seed clear` | Set or forget the seed for this server |
| `/vantage quality <level>` | Pick LOD Quality: lowest, low, medium, high, rtx_5090 |
| `/vantage toggle` | Turn LODs on or off |
| `/vantage reload` | Reload `config/farview.json` |
| `/vantage purge` | Delete stored LODs for the current dimension and rebuild them |

## Config (`config/farview.json`)

`-1` means "pick automatically for this device".

| Key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | Master switch |
| `lodTexture` | LOD Quality | Block texture strength in percent (0 = flat colours, 100 = full textures) |
| `ambientOcclusion` | LOD Quality | `OFF`, `LOW`, `HIGH`: contact shadow where walls meet the ground |
| `shading` | LOD Quality | Advanced: shading strength in percent (overridden by `ambientOcclusion`) |
| `transparentWater` | `true` | See-through LOD water |
| `waterOpacity` | auto | Water opacity in percent (auto = the water texture's own) |
| `lodDistanceChunks` | auto | How far LODs reach |
| `detailDistance` | auto | Blocks out to which full 1-block detail is kept; each level beyond doubles it |
| `generationDetail` | device default | LOD Quality: `LOWEST`, `LOW`, `MEDIUM`, `HIGH`, `RTX_5090` |
| `zoomDetail` | `true` | More LOD detail while zoomed in |
| `generator` | `true` | Generate LODs for unexplored terrain (singleplayer) |
| `fakeTrees` | `true` | Simplified tree canopies in generated forests |
| `caveCulling` | `true` | Fill underground air pockets |
| `workerThreads` | auto | Background threads for generation and meshing |
| `uploadBudgetKb` | auto | Max mesh upload per frame |
| `maxGpuMemoryMb` | auto | Cap on GPU memory for LOD geometry |
| `maxRamMb` | auto (-1) | Cap on RAM for LOD data; far, off-screen LODs are freed first. Auto = the GPU cap |
| `verticalQuality` | LOD Quality | `HEIGHT_MAP`, `LOW`, `MEDIUM`, `HIGH`, `EXTREME`, `PIXEL_ART` |
| `dropoff` | LOD Quality | `LOWEST`, `LOW`, `MEDIUM`, `HIGH`, `EXTREME` |
| `horizontalResolution` | LOD Quality | Finest detail in blocks: 1, 2, 4, 8 or 16 |
| `lodFog` | `true` | Distance fog over the far LODs (fog is always moved to the LOD edge) |
| `fogStart` | `80` | Where LOD fog starts, % of LOD distance |
| `throttleFrameMs` | auto | Pause background work while frames are slower than this |
| `allowIndirectDraw` | `true` | Use GPU multi-draw-indirect when supported |

### Automatic device profiles

| Profile | LOD distance | Detail | Workers | Upload/frame | GPU memory | Throttle |
| --- | --- | --- | --- | --- | --- | --- |
| PC | 256 chunks | 256 blocks | cores/2 (2–8) | 8 MB | 1.5 GB | off |
| Snapdragon 8 Elite (Adreno 830) | 128 chunks | 160 blocks | 3 | 1.5 MB | 384 MB | 24 ms |
| Other high-end phones | 96 chunks | 128 blocks | 3 | 1 MB | 256 MB | 26 ms |
| Other phones | 64 chunks | 96 blocks | 2 | 512 KB | 128 MB | 30 ms |

## Android / Galaxy S25 notes

- Vantage detects Android and the SoC (`SM8750` = Snapdragon 8 Elite) from system properties. It also
  checks the GPU name (Adreno 830, including Turnip, Zink and ANGLE driver names).
- The S25 profile leaves the two prime Oryon cores to the game's render and server threads. It uses 3
  low-priority workers so the phone keeps sustained clocks instead of throttling from heat.
- Geometry is compact (16 bytes per quad, no index buffer), and fragment work is small (one atlas
  texture read, a shading term, per-pixel fog). The per-block texture lookups happen once per quad in the
  vertex shader. Draws go nearest-first, which suits Adreno's tile-based renderer and LRZ. Only water is
  blended.
- Pick **Low** (flat colours) if you want the very cheapest fragment work.
- Under GL translation layers such as MobileGlues, GPU multi-draw is not available. Vantage then draws
  each node in one call and merges nodes that sit next to each other in GPU memory, to keep the number
  of draw calls low.
- If your launcher's driver has problems with indirect draws, turn off **GPU multi-draw** (Performance tab).
- If the phone gets hot, lower `lodDistanceChunks` (try 96) or `workerThreads` (try 2).

## Building

```bash
./gradlew build
```

```bash
./gradlew build -Pmc=26.2
```

Jars are written to `build/libs/`. Shared code lives in `src/client/java`. The small per-version layer
(GPU backend, render hooks, shaders) is in `src/v26_3` and `src/v26_2`.

## Latest changes

- **Seed generation ~28x faster (26.3):** column heights come from one batched sample of the world's real noise
  per LOD node (about 930 ms down to 33 ms for a 1-block node), with exactly the same heights as vanilla.
  26.2 and Forge 1.20.1 use vanilla's own chunk interpolation shared across each chunk's columns: about 33x
  faster at 1-block detail (2.1 s down to 64 ms per node), 15x at 2 blocks, 5x at 4 blocks, same heights as vanilla.
- **Voxy-style detail selection:** detail follows how big terrain looks on screen: 3D distance (terrain far below
  or above you gets coarser) and screen resolution (1440p/4K get up to 2x more detail, never less than set).
- **Fewer triangles:** ground under tree canopies, overhangs and leaf undersides are merged into large quads,
  like walls and open ground already were.
- **No RAM creep:** a hard memory limit (Memory Limit setting) frees far, off-screen LODs first; removed LODs skip
  queued loads; tree data from old worlds is released.
- **Trees:** ragged canopy edges, stepped spruces, 2x2 trunks for giant trees.

- **Video Settings tab:** with Sodium installed, Vantage has its own tab in Video Settings (Quality, Look, Seed Generation, Performance pages), like Iris. The Mod Menu button and `/vantage` still open the standalone menu.
- **Hole fix:** with a low vanilla render distance, LODs now also fill the area directly below you when you are high up (vanilla's render distance is spherical, so the terrain under you is out of its range).
- **World border:** LODs stop at the world border (setting: Limit to World Border).
- **Quality:** higher default detail distances for every preset, finer generation on Medium and up, faster default uploads on Snapdragon 8 Elite.

## Auto-generation, seeds, trees and thin blocks

- **Auto-Generate LODs** (Quality tab, Video Settings page, `/vantage autogen`): turn it off to stop all background terrain generation. You then see only saved LODs plus LODs built from chunks you load, so exploring still fills things in.
- **Seed generator** (multiplayer): `/vantage seed <seed>` makes Vantage compute vanilla Overworld/Nether terrain from the server's seed, with no server help. `/vantage seed clear` forgets it. This works only on servers with vanilla world generation; the End is not supported. It is an independent implementation, not code from any other mod.
- **Trees:** generated forests now have trunks and species-shaped canopies (round oak/birch/jungle, spruce cones, flat acacia/dark oak), placed deterministically from the seed. Toggle with Fake Trees.
- **Skip Thin Blocks:** fences, walls, bamboo, panes, ladders, doors, vines, torches, flowers and similar blocks are left out of LODs and only appear as real blocks up close.

## v0.2 notes
- Renamed to **Vantage** (internal mod id and config path stay `farview`, so existing settings carry over).
- The only settings UI is **Video Settings -> Vantage** (Sodium). The Options-screen button, Mod Menu screen and `/vantage config` are gone.
- Trees are now seed-driven: each chunk's tree count, species, height and position come from the biome's real tree features plus the world seed, so forests match the biome's density and species mix.
- Frame pacing: per-frame uniform/command buffers are triple-buffered and node uploads are a single write, to cut vsync stutter.
- Untested in-game; please report logs.

## Servers
On a multiplayer server Vantage asks for the world seed once with `/seed` (toggle: *Fetch Server Seed*; the reply is hidden from chat) and then generates LODs from it like singleplayer. If you can't run `/seed`, set it with `/vantage seed <seed>`; otherwise LODs come from chunks you load.


## Forge 1.20.1
Versions: bump `mod_version` in `gradle.properties` and `version` in `vantage-forge/build.gradle` together on every release (minor for features, patch for fixes), and update `.github/release-notes.md`; the release is tagged `v<version>`.

`vantage-forge/` is the Forge 1.20.1 port (Embeddium settings page, Oculus-aware). It needs ForgeGradle, so it builds in GitHub Actions (`.github/workflows/vantage-forge.yml`); the latest build is in `dist/`. Untested in-game.
