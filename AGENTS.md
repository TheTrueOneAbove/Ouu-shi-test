# Agents working on Vantage

Two agents share this repo: Claude (Claude Code) and Gemini (Antigravity). This file is the contract between them.

## Branches
- Claude: `claude/relaxed-keller-dq2bxs`. Gemini: `gemini/<task>`.
- Only the user approves pushes to `main`. A push to `main` makes CI build all 3 jars and publish release `v<mod_version>`.
- Before pushing, run `git fetch` and merge. Never force-push the other agent's branch.

## Layout (since 3.4.2-vantage.1)
- `vantage-dh/` is the shipped mod: a fork of Distant Horizons 3.4.1 (LGPL v3, see `vantage-dh/NOTICE.md`). Keep the licence files and headers, and keep the source public.
- The old FarView engine (`src/`, `vantage-forge/`) stays in the repo but is no longer released.
- Mod id stays `distanthorizons`, so Iris/Oculus DH support works. Keep `mod_version` above 3.4.1: Iris refuses DH <= 3.3.4. Do not install next to real DH.
- Ownership: Claude does the render and fabric code; Gemini does config and UI (`coreSubProjects/core/.../config/`, `common/.../gui/`). Say in the hand-off note if you touched the other side.

## Build (in `vantage-dh/`, JDK 25 plus a JDK 17 for Forge)
- `./gradlew fabric:assemble -PmcVer=26.3.0`, `-PmcVer=26.2.0`, `./gradlew forge:assemble -PmcVer=1.20.1`.
- CI (`vantage-dh.yml`) builds all 3 and on `main` publishes release `v<mod_version>`.

## Autotest (before every release)
- `./tools/autotest.sh 26.3 [iris] [seedgen]` and the same for 26.2 (Linux, Xvfb + Mesa). `iris` adds Sodium, Iris and Bliss from Modrinth. `VANTAGE_BORDER=2000` sets a world border. Autotest turns on `-Dvantage.hintcheck`, which checks the fast seed-noise height search against the slow one; `grep hintcheck` in the log must say 0 wrong. It makes a world, flies, teleports 3000 blocks, takes 4 screenshots in `vantage-dh/run/client/screenshots/`, and quits. Look at every screenshot and check the errors it lists.
- `seedgen` arg adds the Distant Horizons SeedGen addon (ARR, never commit its jar). It mixes into DH internals: keep `WorldGeneratorInjector.worldGeneratorByLevelWrapper` a `HashMap`, and after DH changes check its "leaving out" and "Mixin apply" log lines.
- Generator plan `SEED_GEN` (menu "SeedGen (fastest)", default) is Vantage's own seed-noise surface gen, sampled sparsely at all details (biome cache per sample), stamps stand-in villages/outposts via `isStructureChunk` (MC 1.19.4+). Old SURFACE_* configs migrate once (`vantageSeedGenMigrated`). GL post-process FBO textures must be GLES-valid (RGBA8/UNSIGNED_BYTE), never RGBA16+4_4_4_4. It is appended last in `EDhApiGeneratorPlan` (network sends ordinals) and goes out to servers as `SURFACE_ONLY`. Never reorder that enum; test plan logic by flags, not `== SURFACE_ONLY`.
- Forge has no autotest yet. Software GL only: no phone or MobileGlues, and FPS numbers are relative only.

## Rules
- Bump `mod_version` in `vantage-dh/gradle.properties` for every release, and update `.github/release-notes.md`.
- Only autotest counts as in-game testing. Phone is untested unless the user says so; say that in notes.

## Hand-off
When you finish, push your branch and add a line to the log below: who, branch, what changed, what is unverified.

### Log
- Claude, 0.3.5: GPU arena compaction (`LodRenderer.compact`, `Arena.lower`, `GpuBackend.move`). Not tested in-game.
- Gemini, `gemini/start`: Audited `vantage-forge/` vs `src/client/` and documented gaps/differences in `vantage-forge/FORGE_PARITY.md` (no rendering or Java code changed; not tested in-game).
- Claude, 0.3.6: fixed Forge `splitDistance` (now uses `splitD`) and `onFog` (keeps vanilla fog when LOD range is shorter), both from Gemini's audit. Not tested in-game.
- Gemini, `gemini/start`: Added `Pause Work Above` (`throttleFrameMs`) to `EmbeddiumPage` and `unuploaded meshes` to `VantageForge.stats`. Not compiled locally or tested in-game (Forge built by CI).
- Claude, 0.3.8: autotest (`AutoTest.java`, `tools/autotest.sh`, Forge CI job); stale queued loads dropped after 5 s (`LodWorld.load`). Autotested on all 3 builds with software GL; phone/Iris untested.
- Claude, 3.4.2-vantage.1: switched to a Distant Horizons 3.4.1 fork (`vantage-dh/`) for FPS. Phone defaults, AWT cloud fix, 26.3 screenshot fix, autotest port. Autotested Fabric 26.3 (plain + Iris/Bliss) and 26.2; Forge built only.
- Claude, 3.4.2-vantage.2: phone defaults removed (stock DH values, config version 7 resets old configs), SURFACE_ONLY default, hinted seed-noise height search (2-3x, 0 wrong), no gen outside the world border. Radius above 4096 stops DH gen, so the max stays 4096. Autotested 26.3 (plain + Iris), 26.2; Forge booted. Iris on software GL queues no LOD gen (same with SURFACE_THEN_CHUNKS, so not new; unexplained).
- Claude, 3.4.2-vantage.3: radius max 65536 (`LodQuadTree.threadPoolCanAcceptWorldGenTasks` no longer counts the waiting-for-parent list, which blocked gen above 4096); seed+biome trees in `DhRoughSurfaceGenerator.addTree`; `PriorityTaskPicker` keeps Render Loader to threads-1 (its tasks block on GPU upload, starving IO/gen under Iris; found with jstack); SURFACE_ONLY skips the server-health pause.
- Claude, 3.4.2-vantage.4: `DependencySetup` AUTO engine → OPEN_GL when MC renders on OpenGL (MobileGlues DH fixes and Iris need the GL path; Blaze drew nothing on phone and the Blaze→Iris swap preceded an Adreno SIGSEGV). `CONFIG_FILE_VERSION` back to 6: a bump wipes DroidBridge-written configs.
- Claude, 3.4.2-vantage.8: SeedGen addon's `StandInTerrainMixin` targets 3.3.3 signatures `LodRenderSection.getRenderSourceForPos(long, EDhDirection)` and `FullDataToRenderDataTransformer.transformFullDataToRenderSource(FullDataSourceV2, IClientLevelWrapper)`; keep both (our extras go via ThreadLocals `RENDER_DEF`/`ADJ_DIR`) and never add another method with those names first in the class (its plugin checks the first match). A/B with `tools/stock-seedgen.sh`. SSAO blur spatial weights hoisted (identical output).
- Claude, 3.4.2-vantage.9: `lodChunkRenderDistanceRadius` has `setUseApiOverwrite(false)`: SeedGen's `ExtendedRenderDistance.clear` API-sets 4096 and locked the slider.
- Claude, 3.4.2-vantage.10: no `Multi-Release` (shadowJar `addMultiReleaseAttribute = false`, none on `jar`): unimined remapJar strips META-INF/versions, so Forge securejarhandler crashed on the missing dir. Check final Forge jar with `SecureJar.from(Path)`; verified by booting a real Forge 47.4.20 dedicated server with the prod jar.
- Claude, 3.4.2-vantage.11: `LodQuadTree.loadQueuedSections` alternates near visible reloads (<512 blocks) with DH's normal order; reloads were always last, so sections drawn from `DOWN_SAMPLED` parent data stayed as slabs. Do not put near reloads strictly first: that starves near first loads and the horizon. Repro: `VANTAGE_FLY=true ./tools/autotest.sh 26.3`, best with `VANTAGE_TOML` set to radius 256 and overdrawPrevention 0.1, and `renderDistance:3` in `run/client/options.txt`. `VANTAGE_REUSE=true` reopens the last world; SeedGen on, then removed, in one world refines fine. Slab repro was without Iris (2 fps on software GL); phone untested.
- Claude, 3.4.2-vantage.12: opaque quads of sections over 4000 quads go in 2 buffers (`LodQuadBuilder.makeVertexBuffers`): faces that can point at the player when it's built, and the hidden sides. `LodBufferContainer.updateVisibleFaces` drops the hidden one per frame, so `getVboOpaqueWrappers()` is filtered for our GL/Blaze loops and Iris's own loop alike. Measured 28-30% fewer opaque quads at 1 draw per section. Don't split per direction (3.5x the draw calls) or treat DOWN as hidden (landing after a flight then doubles most sections' draws). Off in the shadow pass, with earth curvature and with wireframe; never for transparent buffers (Iris draws them two-sided) or models. `LodRenderer.renderTerrain` passes only sections with buffers for that pass. Method signatures kept for SeedGen (5 "leaving out" lines is normal). Picture check: `VANTAGE_AB=true` + `tools/pixdiff.py`; `-Dvantage.noFaceCull=true` only turns the filter off, the buffers stay split. Phone and Oculus shadows unverified.
