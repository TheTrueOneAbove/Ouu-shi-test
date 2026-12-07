# FarView

A level-of-detail (LOD) terrain mod for **Minecraft 26.2 and 26.3** (Fabric, client side). It draws
simplified terrain far past the vanilla render distance (up to 1024 chunks), on PC and on Android
launchers such as DroidBridge. It is tuned for the **Snapdragon 8 Elite (Galaxy S25)**.

It works with both the **OpenGL and Vulkan** backends. FarView only uses Minecraft's own GPU API, so
whichever backend you pick in the video settings, the mod's LODs use it too.

## Install

1. Install Fabric Loader (0.19.5 or newer) and Fabric API for your game version.
2. Drop the matching jar into `mods/`:
   - `farview-<version>+mc26.3.jar` for 26.3
   - `farview-<version>+mc26.2.jar` for 26.2
3. Java 25 is required (the same as the game itself).

Do not run FarView alongside Distant Horizons or Voxy; they draw the same thing. For shader packs, add
Iris (26.3); see below.

### Compatibility

FarView hooks the *call* that draws opaque terrain, not the vanilla terrain renderer itself. That means
it also works when **Sodium** (or another mod) replaces the terrain renderer. Its fog change runs before
Sodium reads the fog, so real chunks and LODs blend the same way. The hooks were checked against
Sodium 0.9.4's source. The other mods in a typical mobile pack (Lithium, ImmediatelyFast, ModernFix,
FerriteCore, EntityCulling, MoreCulling, BadOptimizations, ScalableLux, Mod Menu) don't touch the
code FarView hooks.

### Shader packs (Iris)

On **26.3**, FarView works with **Iris 1.12.1** (tested against its API and source, not yet in-game). While a
shader pack is on, FarView hands its LODs to the pack's own terrain and water programs through Iris's
public API (`assignPipeline`), so LODs get the pack's lighting and colours. This is the same
mechanism Iris offers every mod.

- LOD geometry is converted to the standard terrain vertex layout while a pack is active, about 13× larger
  per quad. FarView rebuilds the LODs automatically when you turn a pack on or off, and lets them use up to
  3× the normal GPU memory cap.
- How good it looks depends on the pack. Packs built for Distant Horizons or Voxy use those mods' own
  dedicated programs (`dh_terrain`, Voxy's patches), which FarView cannot provide. Many packs also fade
  everything out at the vanilla render distance (`far`), which can hide distant LODs.
- LODs don't cast shadows in shader packs yet.
- LOD water is drawn in the shader pack's water (translucent) phase, so packs give it their own water
  look. (Drawing it in the opaque phase is what caused the `no attachment group for terrain_translucent`
  crash in earlier builds.)
- Iris only supports the OpenGL backend, so this mode is OpenGL only.
- On 26.2, LODs are drawn as normal and are not shader-pack aware.

## Quality presets

Like Distant Horizons, a single **Quality** setting picks everything at once:

| Preset | LOD distance | Full-detail radius | Vertical quality | Drop-off | Horizontal res. | Block texture | Shading |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Low | 64 chunks | 96 blocks | Low | Low | 2 blocks | off | off |
| Medium | 128 chunks | 160 blocks | Medium | Medium | 1 block | 60% | 60% |
| High | 256 chunks | 256 blocks | High | High | 1 block | 100% | 100% |
| Extreme | 512 chunks | 384 blocks | Extreme | Extreme | 1 block | 100% | 100% |
| Auto (default) | tuned for your device (see the profiles below) | | | | |

Changing one of those settings afterwards marks the preset **(custom)**. Clicking the preset button again
resets it. You can also use `/farview preset <low|medium|high|extreme|auto>`.

## Detail settings (like Distant Horizons)

Each of these follows the preset until you change it. In the menu, the first position, **Preset (...)**, shows
what the current preset picks.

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

## Looks

- **Shading:** every side of the terrain gets its own brightness like vanilla blocks, plus sky light,
  block light and day/night. There is also a soft shadow where walls meet the ground.
- **Block texture:** the same idea as Distant Horizons' noise texture. Each block gets its own slightly
  different tone, plus a finer 4×4 "pixel" layer up close. It is computed in the shader from the block
  position, so it needs no texture memory. It fades out once a block is smaller than a pixel, so distant
  terrain never shimmers.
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

- **Mod Menu** → FarView → Config button
- The **"FarView..." button** in the top-left corner of the Options screen (handy on phones)
- `/farview config`

Settings are split into tabs, like Distant Horizons' menu:

- **Graphics:** quality preset, on/off, LOD distance, full-detail radius, vertical quality, detail
  drop-off, horizontal resolution, block texture, shading, transparent water, water opacity, fog, cave
  culling
- **Generation:** unexplored-terrain generator, fake trees, delete stored LODs
- **Performance:** worker threads, upload per frame, GPU memory cap, pause threshold, GPU multi-draw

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
  world is instant. LODs saved by older FarView builds are rebuilt once (the format changed).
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
| `/farview config` | Open the settings menu |
| `/farview` or `/farview stats` | Device profile, GPU memory, nodes drawn, draw calls, generator speed |
| `/farview distance <chunks>` | Set the LOD distance (16–1024) |
| `/farview preset <name>` | Pick a quality preset: low, medium, high, extreme, auto |
| `/farview toggle` | Turn LODs on or off |
| `/farview reload` | Reload `config/farview.json` |
| `/farview purge` | Delete stored LODs for the current dimension and rebuild them |

## Config (`config/farview.json`)

`-1` means "pick automatically for this device".

| Key | Default | Meaning |
| --- | --- | --- |
| `enabled` | `true` | Master switch |
| `quality` | `AUTO` | Preset: `AUTO`, `LOW`, `MEDIUM`, `HIGH`, `EXTREME` |
| `lodTexture` | preset | Block texture strength in percent (0 = flat colours, up to 200) |
| `shading` | preset | Wall-foot shading strength in percent |
| `transparentWater` | `true` | See-through LOD water |
| `waterOpacity` | auto | Water opacity in percent (auto = the water texture's own) |
| `lodDistanceChunks` | auto | How far LODs reach |
| `detailDistance` | auto | Blocks out to which full 1-block detail is kept; each level beyond doubles it |
| `generator` | `true` | Generate LODs for unexplored terrain (singleplayer) |
| `fakeTrees` | `true` | Simplified tree canopies in generated forests |
| `caveCulling` | `true` | Fill underground air pockets |
| `workerThreads` | auto | Background threads for generation and meshing |
| `uploadBudgetKb` | auto | Max mesh upload per frame |
| `maxGpuMemoryMb` | auto | Cap on GPU memory for LOD geometry |
| `verticalQuality` | preset | `HEIGHT_MAP`, `LOW`, `MEDIUM`, `HIGH`, `EXTREME`, `PIXEL_ART` |
| `dropoff` | preset | `LOWEST`, `LOW`, `MEDIUM`, `HIGH`, `EXTREME` |
| `horizontalResolution` | preset | Finest detail in blocks: 1, 2, 4, 8 or 16 |
| `extendFog` | `true` | Move fog out to the LOD edge |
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

- FarView detects Android and the SoC (`SM8750` = Snapdragon 8 Elite) from system properties. It also
  checks the GPU name (Adreno 830, including Turnip, Zink and ANGLE driver names).
- The S25 profile leaves the two prime Oryon cores to the game's render and server threads. It uses 3
  low-priority workers so the phone keeps sustained clocks instead of throttling from heat.
- Geometry is compact (16 bytes per quad, no index buffer), and fragment work is small (colour, a
  two-hash block texture, a shading term, per-pixel fog). Draws go nearest-first, which suits Adreno's
  tile-based renderer and LRZ. Only water is blended.
- The Auto preset on the S25 uses 80% block texture and shading. Pick **Low** if you want the very
  cheapest fragment work.
- Under GL translation layers such as MobileGlues, GPU multi-draw is not available. FarView then draws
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
