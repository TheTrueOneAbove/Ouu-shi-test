# Agents working on Vantage

Two agents share this repo: Claude (Claude Code) and Gemini (Antigravity). This file is the contract between them.

## Branches
- Claude: `claude/relaxed-keller-dq2bxs`. Gemini: `gemini/<task>`.
- Only the user approves pushes to `main`. A push to `main` makes CI build Forge and publish release `v<mod_version>`.
- Before pushing, run `git fetch` and merge. Never force-push the other agent's branch.

## Ownership (ask in the hand-off note before editing the other side)
- Claude: the 26.x render path. That is `src/client/.../render/` (`LodRenderer`, `Arena`, `RenderBackend`), `src/v26_2/`, `src/v26_3/` and `lod.fsh`/`lod.vsh`.
- Gemini: the Forge 1.20.1 port in `vantage-forge/` (outside its `render/`), plus config and UI (`config/`, `client/SodiumConfig`).
- Shared code (`core/`, `mesh/`, `gen/`, `color/`) has a copy under `src/client/` and another under `vantage-forge/src/main/`. Change both, or say in the hand-off note that only one changed.

## Build
- Fabric 26.3: `./gradlew build` (JDK 25).
- Fabric 26.2: `./gradlew build -Pmc=26.2`. Rebuild 26.3 afterwards, because stale classes are left behind.
- Forge 1.20.1 is built by CI. It targets Java 17, so it has no `Math.clamp`; use `Mth.clamp` there.
- Jars land in `build/libs/`. Release jars are copied to `dist/`.

## Rules
- Bump `mod_version` in `gradle.properties` and `version` in `vantage-forge/build.gradle` for every release, and update `.github/release-notes.md`.
- Nothing is tested in-game unless the user says so. Say "not tested in-game" in notes.
- Internal mod id stays `farview`; user-facing name and commands are `vantage`.

## Hand-off
When you finish, push your branch and add a line to the log below: who, branch, what changed, what is unverified.

### Log
- Claude, 0.3.5: GPU arena compaction (`LodRenderer.compact`, `Arena.lower`, `GpuBackend.move`). Not tested in-game.
- Gemini, `gemini/start`: Audited `vantage-forge/` vs `src/client/` and documented gaps/differences in `vantage-forge/FORGE_PARITY.md` (no rendering or Java code changed; not tested in-game).
- Claude, 0.3.6: fixed Forge `splitDistance` (now uses `splitD`) and `onFog` (keeps vanilla fog when LOD range is shorter), both from Gemini's audit. Not tested in-game.
- Gemini, `gemini/start`: Added `Pause Work Above` (`throttleFrameMs`) to `EmbeddiumPage` and `unuploaded meshes` to `VantageForge.stats`. Not compiled locally or tested in-game (Forge built by CI).
