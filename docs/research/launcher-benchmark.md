# Launcher research and integration decisions

**Reviewed:** 2026-12-01 · **Scope:** Android-first Nexora. Desktop implementation is deferred.

## Executive summary

**LeviLauncher-Android** is the strongest near-term reference for Bedrock Android. Its repository declares Apache-2.0 and documents in-launcher APK imports, isolated game versions, native mods, account switching, and resource/world tools. Its code is eligible for careful reuse with required notices, but each module and dependency must be audited before copying. It also supports native Android mods loaded as `.so` libraries (not just Bedrock behavior/resource packs); its official docs link to LeviLamina's Android native-mod development guide. This is a separate integration surface with ABI, game-version, native dependency and crash-risk constraints.

**Zalith Launcher 2** is a strong UI and Java workflow reference: Android Compose + Material 3, based on PojavLauncher, with a substantial dependency inventory. Its GPL-3.0 license is not compatible with simply copying implementation into Nexora while Nexora remains MIT. Reimplement ideas or make a deliberate licensing decision first.

**MB Loader** is a strong Bedrock feature reference: it creates a separate game instance with RenderDragon shader support and offers multiple launch paths (MBL2, Draco and Fuse), add-on import, ForceCloseOreUI, Vibrant Visuals compatibility options, world/screenshot viewers, options editing, overlays, import/export and backup/restore. Its shader support is not merely a shader-pack installer: the launcher supplies a compatible patched/runtime path so supported RenderDragon shader resource packs can be used. Compatibility is coupled to exact Minecraft/loader versions; shader packs still need to be imported and activated as global resources. Google Play also lists DynamicShadows, CustomBuffers and DOFBlur enhancements in a later listing. The current Play Store source is not public; an older GPL-3.0 fork is not verified as the current implementation. The current Play Store app's source is not public. An older public fork, Mrwang2408/MB-Loader, descends from bambosan/MaterialBinLoader-Apk and declares GPL-3.0; it is not verified as the source of the current Play Store app. GPL-3.0 code must not be copied into the current MIT Nexora codebase without a deliberate relicensing decision.

**Cinnabar** is a distinct Rust/Go Bedrock client, not a launcher wrapper. Crucially, it has an experimental Java Edition shader-pack path: it discovers OptiFine/Iris-style packs, parses options/properties, preprocesses and rewrites compatibility GLSL, validates translated modules with Naga, then builds renderer pipelines through wgpu. It also maps Bedrock block/item/entity/biome identities to Java identities so shader uniforms and material lookups can work. This is not a plugin that injects Java shaders into the official Minecraft Bedrock app; Cinnabar owns its own Bedrock renderer. Shader support remains experimental with documented unsupported stages/features and hardware constraints. Android is documented as experimental and targets arm64-v8a with Vulkan. Its source is PolyForm Noncommercial 1.0.0; do not copy or bundle it into Nexora without additional permission and a license review.

**Starling (Rust Edition / Android port)** is an Android port of the Horizon Rust Minecraft Java client. It documents Vulkan, editable touch controls, Android audio/haptics, verified resource downloads and sandboxed native .hmod mods. It is not a generic Java JAR launcher: its README says Fabric/Forge Java mods do not run in that client. Evaluate as a possible separate client provider, not a drop-in Pojav replacement. Its original work is MIT, but retain upstream and third-party notices.

**RustLauncherMC/Launcher** is a useful orchestration reference: separate edition providers, verified downloads, per-installation state, logs/crash reports and signed self-updates. Its own code is MIT, but separately downloaded Horizon/Cinnabar components retain their own licenses.

## Comparison

| Project | Useful product / engineering patterns | Reuse decision |
| --- | --- | --- |
| MB Loader | RenderDragon shader runtime/patch paths (MBL2, Draco, Fuse), add-on import, profiles, worlds/screenshots, options editor, backup and overlays | Current app source unavailable; older GPL-3.0 fork is not a verified current source; concepts only |
| Cinnabar | Rust/Go Bedrock client; experimental OptiFine/Iris Java shader-pack translation via GLSL preprocessing, Naga validation, wgpu pipelines and Java↔Bedrock identity mappings; Vulkan renderer | PolyForm Noncommercial; concepts may inform a clean-room design, no source reuse without permission |
| LeviLauncher Android | APK/version isolation, native-mod boundary, pack/world manager, accounts and package management | Apache-2.0; candidate for audited module reuse with notices |
| Zalith Launcher 2 | Compose navigation, onboarding, Java runtime/renderer controls, mod/resource browser, file manager | GPL-3.0; no direct copy into current MIT codebase |
| Starling | Editable touch controls, Vulkan/resolution options, Android audio/haptics, sandboxed native mods | MIT original work; specialized rewritten client, not general Java launcher |
| RustLauncherMC | Edition-provider separation, verified downloads, installation state, diagnostics and self-update | MIT for its own code; audit component licenses separately |

## Adoption plan

### P0 — Android foundation and Bedrock usability

The next major Bedrock milestone is an in-process runtime host, not more external-app intents. Use LeviLauncher as the main runtime reference, MB Loader for profile/world-management UX, and keep Cinnabar/Starling as separate-client research. The runtime design and acceptance gates are documented in [android-bedrock-runtime.md](../android-bedrock-runtime.md).

1. Keep Home / Library / Tools / Settings navigation. Add first-run onboarding for game detection, SAF limitations, world-folder access and first backup.
2. Add search, sorting, grid/list view and metadata caching to the world library.
3. Extend content management to resource packs and behavior packs only after validating formats, paths and SAF provider behavior.
4. Design a RenderDragon Shader Compatibility Manager as a separate capability: identify Minecraft build and renderer path, expose only verified compatible modes, manage shader resource packs/global activation, preserve original game files and provide rollback. Do not assume shader packs work on vanilla Bedrock just because they import successfully; show compatibility and performance status per game build.
4. Design a RenderDragon Shader Compatibility Manager as a separate capability: identify Minecraft build and renderer path, expose only verified compatible modes, manage shader resource packs/global activation, preserve original game files and provide rollback. Do not assume shader packs work on vanilla Bedrock just because they import successfully; show compatibility and performance status per game build.
5. Adopt an in-process Android Bedrock runtime as the target architecture: host the official APK runtime in Nexora's own Activity and route mutable game data into app-owned, per-instance directories. This is distinct from attempting to read the standalone Minecraft app's private data directory, which remains sandboxed. See [Android Bedrock In-Process Runtime](../android-bedrock-runtime.md).
6. Research a native Bedrock mod system inspired by LeviLauncher/LeviLamina: define a signed/verified mod manifest, ABI and Minecraft-version compatibility checks, explicit user consent, isolated per-instance mod directories, dependency ordering, disable/rollback and crash-safe startup. Do not load arbitrary `.so` files without a clear trust and compatibility model.
7. Track a future Java-shader-on-Bedrock research spike: first build a pack compatibility analyser and format inventory; only implement rendering when Nexora has its own compatible Bedrock renderer. Do not promise Java shader support for the official Minecraft app through a launcher-only integration.
8. Add safe world backup history, restore preview, screenshot browsing and optional map/NBT tools.
9. Add offline crash-report export with bounded logs and explicit user action. No automatic upload.
10. Add process-death recovery for long operations and instrumented SAF tests with a controllable DocumentsProvider.

### P1 — Java Edition after Bedrock Android is stable

1. Select a Java launch engine only after dependency, license and maintenance review. Pojav-derived code is a large native/runtime integration surface.
2. Separate Java runtime, version metadata, libraries/assets, authentication, loader installers and per-instance directories.
3. Use a supported Microsoft ownership flow; store refresh tokens only in Android Keystore-backed encrypted storage.
4. Add Fabric / Quilt / Forge / NeoForge incrementally, with reproducible install plans and explicit incompatibility diagnostics.
5. Add renderer/runtime options with device capability checks, safe defaults and rollback.
6. Add touch controls only when a real game client is integrated; layouts must be editable, exportable and resettable.

### P2 — Quality

- Use shared design tokens; no gradients, excessive cards or ornamental motion.
- Use a consistent vector icon set; avoid emoji as permanent navigation icons.
- Sound effects must be optional, meaningful, muted by default and respect system settings.
- Profile cold start, memory, storage IO, archive operations and Compose recomposition on physical devices.
- Bound network clients with timeouts, response-size limits, HTTPS host allowlists, checksum/signature verification and cancellation.
- Add localization, accessibility semantics, keyboard/controller navigation and dynamic font scaling.
- Maintain third-party notices, dependency inventory, action SHA pins, least-privilege workflow permissions and release provenance.

## LeviLauncher source audit

The Apache-2.0 license permits reuse subject to its conditions, but the inspected modules are not drop-in components for Nexora:

- ContentArchive and ContentFiles use unbounded stream-copy loops and do not enforce Nexora's aggregate archive limits; do not transplant them as-is.
- WorldManager assumes Levi's app-private filesystem layout and launcher-specific GameVersion/LauncherStorage APIs; Nexora's world access is SAF-backed.
- OptionsEditor is path-based and does not impose an allowlist for editable options.
- GamePackageManager is coupled to Levi's package-context, native-library extraction and launch pipeline; it is not a safe standalone module.
- WorldMetadataReader is a useful compact NBT parsing reference, but it reads the whole file into memory (up to its 64 MiB cap) and should be adapted with a smaller streaming bound and dedicated malformed-input tests before use.

Conclusion: Apache-2.0 makes reuse legally possible, not automatically technically safe. No Levi code is copied in this pass. Prefer a narrow, tested port of the required data model/algorithm over importing launcher-specific runtime code.

## License and source rules

- Nexora-authored code is MIT. Apache-2.0 and MIT components can generally be reused when copyright/license notices and other applicable conditions are preserved.
- GPL-3.0 code must not be copied into the current MIT codebase without a deliberate license compatibility/relicensing decision.
- PolyForm Noncommercial source is unsuitable if Nexora may later be commercial unless the rights holder grants additional permission.
- A Google Play feature listing is not a source license.
- Minecraft binaries, assets, sounds, textures, trademarks and game data are not covered by launcher repository licenses.

## References

- [MB Loader — Google Play](https://play.google.com/store/apps/details?id=io.github.bambosan.mbloader)
- [Older MB Loader source fork — GPL-3.0, not verified as current app source](https://github.com/Mrwang2408/MB-Loader)
- [LeviLauncher-Android — Apache-2.0](https://github.com/LiteLDev/LeviLauncher-Android)
- [LeviLauncher Android releases](https://github.com/LiteLDev/LeviLauncher-Android/releases)
- [Zalith Launcher 2 — GPL-3.0](https://github.com/ZalithLauncher/ZalithLauncher2)
- [Starling Android port](https://github.com/Syhpear/starling)
- [Cinnabar — source](https://github.com/cinnabar-mc/cinnabar)
- [Cinnabar Android build notes](https://github.com/cinnabar-mc/cinnabar/blob/dev/docs/android.md)
- [RustLauncherMC unified launcher](https://github.com/RustLauncherMC/Launcher)
- [GitHub Pages custom workflow docs](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages)

## Decisions

- No external launcher code was copied in this pass.
- First deliverable: a standalone download site and documented source-reuse policy.
- LeviLauncher-Android is the first source-code reuse candidate; start with isolated utilities, not the entire application.
- Next product slice: Bedrock onboarding and a searchable content library.
