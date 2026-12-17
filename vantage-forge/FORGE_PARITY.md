# Vantage Forge (1.20.1) vs Fabric (`src/client/`) Parity Audit

Audit of `vantage-forge/` compared against `src/client/` (and `src/v26_2/`, `src/v26_3/`). No rendering code or Java files were changed.

## 1. Missing Features & Bugs in Forge

### Config & Embeddium UI (`FarViewConfig.java`, `EmbeddiumPage.java` vs `SodiumConfig.java`)
- **`FarViewConfig.packWater` missing:** Fabric has `public boolean packWater = true;` to switch shader-pack water between the pack's water shader and plain LOD water. Forge does not have this field (nor `frameGeneration`, which is 26.3-only).
- **`EmbeddiumPage` is missing options that exist in `SodiumConfig`:**
  - `Pause Work Above` (`throttleFrameMs`) — `FarViewConfig.throttleFrameMs` / `rThrottleMs` and `Workers.java` already implement this on Forge, so it is only missing from the Embeddium UI.
  - `LOD Shadows` (`lodShadows`) — `FarViewConfig.lodShadows` exists in Forge, missing from UI (shadow pass integration is also not implemented).
  - `Shader Pack Water` (`packWater`).
  - `GPU Multi-draw` (`allowIndirectDraw`) — `FarViewConfig.allowIndirectDraw` exists, omitted from UI because `GpuBackend.supportsIndirect()` returns `false`.
  - `Frame Generation` (`frameGeneration`, 26.3-only).

### Commands & Lifecycle (`VantageForge.java` vs `FarViewClient.java`, mixins)
- **`/vantage stats` omissions:** `VantageForge.stats` omits `, shader-pack mode` (when `perNodeDraws()`) and `, unuploaded meshes %.1f MB` (`Mesh.LIVE_BYTES.get() / 1048576.0`).
- **`/vantage seed <seed>` message:** Forge omits ` (vanilla Overworld/Nether only)`.
- **Fog handling (`VantageForge.onFog` vs `FogRendererMixin.java`):**
  - `onFog` does not check `end > vanillaEnd` before overriding `nearPlaneDistance` / `farPlaneDistance`, so setting LOD distance below vanilla render distance could pull fog inward.
  - `onFog` does not stretch `skyEnd` or open-air environmental haze (`environmentalStart` / `environmentalEnd` when `end > 1024`), and `GpuBackend.FOG[0..1]` hardcodes `1.0e9f`.
- **Client shutdown:** `VantageForge` uses `Runtime.getRuntime().addShutdownHook(...)` instead of a client stopping lifecycle event.

### Rendering & Shader-Pack Integration (`LodRenderer.java`, `GpuBackend.java`, `OculusCompat.java` — *not modified*)
- **`LodRenderer.splitDistance` out of sync (bug):** `prepare()` computes `splitD[...]` with adaptive quality and `1.2x` monotonic ring spacing (matching Fabric), but `splitDistance(int level, double detail)` still returns `detail * growPow[...]` instead of `splitD[...]`.
- **Missing shadow frustum culling in `LodRenderer`:** Fabric's `cmdNode`, `curNode`, `shadowFilter(...)`, `shadowBatches`, and `shadowCmds` are missing in Forge's `drawShadow(...)`.
- **Minimal Oculus integration (`OculusCompat.java` vs `26.3` `IrisCompat.java` + `GpuBackend.java`):**
  - `OculusCompat` only checks `IrisApi.getInstance().isRenderingShadowPass()` (to skip LOD drawing during shadow passes) and defines an unused `packInUse()` helper.
  - Missing pipeline assignment (`assignPipeline` for `TERRAIN_SOLID` / `TRANSLUCENT`), 52-byte `QuadExpander` vertex expansion (`QuadExpander.java` is present in `vantage-forge/render/` but unused), shadow pass rendering (`assignPipelineShadow` / `drawShadow`), `mc_Entity` block IDs (`WorldRenderingSettings.getBlockStateIds()`), and `waterInTranslucentPhase()`.

## 2. Intentional / Platform & Version Differences (1.20.1 + Java 17)

- **UI layout:** `EmbeddiumPage` uses one `OptionPage("Vantage")` with 6 `OptionGroup`s (and puts `LODs Enabled` in group 2 with `Auto-Generate LODs`), whereas `SodiumConfig` creates 4 pages (`Quality`, `Look`, `Seed Generation`, `Performance`) with color theme `0x4FA3E0` and mod version.
- **No mixins on Forge:** Instead of `CameraMixin` + `FogRendererMixin` + `SpriteContentsAccessor`, Forge uses `RenderLevelStageEvent.Stage.AFTER_SKY` with a custom `GpuBackend.PROJECTION` (`near = 2.0f`), calls `FarView.drawInPassGl()` -> `LodRenderer.drawAll()`, and clears `GL_DEPTH_BUFFER_BIT` before real terrain renders. `FarView` adds `viewMatrix` / `fov` state for this.
- **Chat feedback:** `VantageForge.say(...)` writes directly to `Minecraft.getInstance().gui.getChat().addMessage(...)` instead of `CommandSourceStack.sendFeedback(...)`.
- **OpenGL 3.3 backend (`GpuBackend.java`):** Uses direct LWJGL GL calls (`supportsIndirect() == false`, `supportsBaseInstance() == false`, per-command `glDrawArraysInstanced` + `glVertexAttrib*Pointer`, custom `#version 330 core` GLSL shaders in `shaders/gl/lod.vsh` & `lod.fsh`, and `GL_COLOR_ATTACHMENT0` draw-buffer restriction when an FBO is bound), instead of Mojang `RenderPipeline` + `std140` UBOs.
- **Java 17 & MC 1.20.1 API adaptations:**
  - `Mth.clamp` instead of `Math.clamp` across `FarViewConfig`, `FastGenerator`, `ChunkIngestor`, `LodRenderer`, `QuadExpander`, `BlockColors`, `EmbeddiumPage`.
  - `FarView`: `level.dimension().location()`, `mc.gameDirectory.toPath()`, `level.getMinBuildHeight()`.
  - `FarViewConfig`: `Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("farview.json")`.
  - `ChunkSnapshot`: `chunk.getPos().x` / `z`, `getMinSection()`, `bio instanceof PalettedContainer<Holder<Biome>> pc ? pc.copy() : bio`.
  - `FastGenerator`: `getMinBuildHeight()`, `coldEnoughToSnow(pos)`, `k.location()`, `Blocks.ORANGE_TERRACOTTA`.
  - `BiomeTint`: `TINT_DRY_FOLIAGE` falls back to `b.getFoliageColor()` (1.20.1 `Biome` has no `getDryFoliageColor()`).
  - `BlockColors`: uses `BakedModel` / `BakedQuad`, `blockColors.getColor`, and direct PNG reads from `ResourceManager` (`IMAGES` cache, ABGR `getPixelRGBA`) instead of `BlockStateModelSet`, `BlockTintSource`, and `SpriteContentsAccessor` (ARGB `getPixel`); uses `Blocks.GRASS` and omits newer blocks (`SHORT_GRASS`, `BUSH`, `LEAF_LITTER`, `FlowerBedBlock`).
  - `TreeData`: 1.20.1 feature/provider APIs plus Forge SRG method names (`m_..._`) in the `InvocationHandler`.
  - `LodRenderer`: calls `levelRenderer.isChunkCompiled(...)` directly instead of `Compat.sectionReady(...)`.
  - `mods.toml`: does not declare `distanthorizons` / `voxy` incompatibilities (unlike `fabric.mod.json` `breaks`).

## 3. Identical Shared Files

The following files are byte-for-byte identical between `vantage-forge/src/main/` and `src/client/`:
- `core/`: `Columns.java`, `LodNode.java`, `LodWorld.java`, `NodeData.java`, `NodeKey.java`, `Seg.java`
- `mesh/`: `LodMesher.java`, `Mesh.java`
- `platform/`: `DeviceProfile.java`
- `render/`: `Arena.java`, `RenderBackend.java`
- `storage/`: `LodStorage.java`
- `work/`: `Workers.java`
- `resources/assets/farview/icon.png`
