# ARMSX2 v8.0.1 (com.m32bit.videogames) — Technical Research

**Source:** `/storage/emulated/0/Aether/ps2-extracted/` (split APK: base + arm64-v8a + ru + xxhdpi)
**Package:** `com.m32bit.videogames` | **Version:** 8.0.1 (versionCode 801) | **minSdk:** 26 | **targetSdk:** 36

---

## 1. Architecture Overview

| Component | Implementation |
|-----------|----------------|
| **Core** | **Native PCSX2 port** (not libretro) — `libpcsx2.so` downloaded at runtime from GitHub releases |
| **Renderer** | **Vulkan** (primary) + **OpenGL via ANGLE** (GL→Vulkan translation) |
| **GPU Drivers** | Auto-downloads optimized **Turnip (Adreno)**, **Mali (Panfrost/Valhall)**, **Exynos (Xclipse)**, **PowerVR** Vulkan ICDs |
| **Native Bridge** | **SDL3** — `nativeInitMainThread`, `nativeRunMain`, `nativeSetupJNI`, `nativePause`, `nativeResume`, `nativeQuit` |
| **Hook Libraries** | `libarmsx2_discord.so`, `libhook_impl.so`, `libmain_hook.so`, `libfile_redirect_hook.so`, `libgsl_alloc_hook.so` |
| **Libretro Cores (bundled)** | fceumm, genesis_plus_gx, pcsx_rearmed, ppsspp, citra, mupen64plus_next, stella, desmume, mgba, snes9x, melonds, dosbox_pure, fbneo, mame2003_plus, gambatte, handy, mednafen_*, prosystem, stella, etc. |

---

## 2. PCSX2 Core Settings (EmuCore/) — COMPLETE LIST FROM STRINGS

### 2.1 CPU / Recompiler
```
EmuCore/CPU/Recompiler/EnableEE           — EE Recompiler (JIT)
EmuCore/CPU/Recompiler/EnableVU0          — VU0 Recompiler
EmuCore/CPU/Recompiler/EnableVU1          — VU1 Recompiler
EmuCore/CPU/Recompiler/EnableVUAot        — VU AOT Compilation
EmuCore/CPU/Recompiler/EnableIOP          — IOP Recompiler
EmuCore/CPU/Recompiler/EnableFastmem      — Fastmem Optimization
EmuCore/CPU/Recompiler/fpuFullMode        — Full FPU Mode
EmuCore/CPU/Recompiler/fpuExactMode       — Exact FPU Mode
EmuCore/CPU/Recompiler/fpuOverflow        — FPU Overflow Handling
EmuCore/CPU/Recompiler/fpuExtraOverflow   — Extra FPU Overflow
EmuCore/CPU/Recompiler/Vu1InlineFmacStall — VU1 Inline FMAC Stall
EmuCore/CPU/Recompiler/Vu1CrossBlockPState
EmuCore/CPU/Recompiler/Vu1FmacInstanceRouting
EmuCore/CPU/Recompiler/Vu1InlineDrainTestPipes
EmuCore/CPU/ExtraMemory                   — Extra Memory Allocation
EmuCore/CPU/FPU.Roundmode                 — FPU Rounding Mode
EmuCore/CPU/VU0.Roundmode                 — VU0 Rounding Mode
EmuCore/CPU/VU1.Roundmode                 — VU1 Rounding Mode
```

### 2.2 Speedhacks
```
EmuCore/Speedhacks/EECycleRate           — EE Cycle Rate (0=Off, 1-3=Presets)
EmuCore/Speedhacks/EECycleSkip           — EE Cycle Skip
EmuCore/Speedhacks/IntcStat              — INTC Stat Hack
EmuCore/Speedhacks/WaitLoop              — Wait Loop Hack
EmuCore/Speedhacks/vuNeonFusions         — VU NEON Fusion (ARM SIMD)
EmuCore/Speedhacks/vuSkipStallSim        — VU Skip Stall Simulation
EmuCore/Speedhacks/vuDeferredWrites      — VU Deferred Writes
EmuCore/Speedhacks/DynamicEECycleRate    — Dynamic EE Cycle Rate
EmuCore/Speedhacks/fastCDVD              — Fast CDVD Access
EmuCore/Speedhacks/iopThread             — IOP on Separate Thread
EmuCore/Speedhacks/iopThreadLag          — IOP Thread Lag Compensation
EmuCore/Speedhacks/vu1Instant            — VU1 Instant Mode
EmuCore/Speedhacks/vuFlagHack            — VU Flag Hack
EmuCore/Speedhacks/vuThread              — VU Thread (MTVU - Multi-Threaded microVU)
```

### 2.3 GS / Graphics (Renderer)
```
EmuCore/GS/Renderer                      — Renderer Backend: "Vulkan" / "OpenGL" / "Software"
EmuCore/GS/AndroidUseAngleOpenGL         — Use ANGLE (OpenGL→Vulkan translation)
EmuCore/GS/AndroidGpuProfileOverride     — GPU Profile Override: "Adreno", "Mali", "PowerVR", "Xclipse", "Auto"
EmuCore/GS/AspectRatio                   — Aspect Ratio: "4:3", "16:9", "Stretch", "Custom", "Auto"
EmuCore/GS/CustomAspectRatio             — Custom Aspect Ratio Value (float)
EmuCore/GS/IntegerScaling                — Integer Scaling (nearest-neighbor upscale)
EmuCore/GS/TextureUpscale                — Texture Upscale Factor: 2x, 3x, 4x, 5x, 6x
EmuCore/GS/Upscaler                      — Upscaler Algorithm: "FSR", "CAS", "Anime4K", "xBR", "None"
EmuCore/GS/upscale_multiplier            — Upscale Multiplier (float)
EmuCore/GS/MaxAnisotropy                 — Max Anisotropy: 1x, 2x, 4x, 8x, 16x
EmuCore/GS/TriFilter                     — Trilinear Filtering
EmuCore/GS/hw_mipmap                     — Hardware Mipmapping
EmuCore/GS/mipmap                        — Mipmapping Enable
EmuCore/GS/Filter                        — Texture Filter: "Nearest", "Bilinear", "Trilinear", "Anisotropic"
EmuCore/GS/FXAA                          — FXAA Anti-Aliasing
EmuCore/GS/FSRSharpness                  — FSR Sharpness (0.0-1.0)
EmuCore/GS/CASMode                       — CAS Mode: "Off", "Quality", "Balanced", "Performance"
EmuCore/GS/CASSharpness                  — CAS Sharpness (0.0-1.0)
EmuCore/GS/SGSRSharpness                 — SGSR Sharpness
EmuCore/GS/ShadeBoost                    — Shade Boost Enable
EmuCore/GS/ShadeBoost_Brightness         — Shade Boost Brightness
EmuCore/GS/ShadeBoost_Contrast           — Shade Boost Contrast
EmuCore/GS/ShadeBoost_Gamma              — Shade Boost Gamma
EmuCore/GS/ShadeBoost_Saturation         — Shade Boost Saturation
EmuCore/GS/TVShader                      — TV/CRT Shader Enable
EmuCore/GS/ShaderChainEnabled            — Shader Chain Enable
EmuCore/GS/ShaderChainPreset             — Shader Chain Preset Name
EmuCore/GS/ShaderChainParams             — Shader Chain Parameters (JSON)
EmuCore/GS/TexturePreloading             — Texture Preloading
EmuCore/GS/PrecacheTextureReplacements   — Precache Texture Replacements
EmuCore/GS/LoadTextureReplacements       — Load HD Texture Packs
EmuCore/GS/LoadTextureReplacementsAsync  — Async Texture Loading
EmuCore/GS/DumpReplaceableTextures       — Dump Replaceable Textures
EmuCore/GS/OverrideTextureBarriers       — Override Texture Barriers
EmuCore/GS/CoalesceRenderPasses          — Coalesce Render Passes
EmuCore/GS/DisableFramebufferFetch       — Disable Framebuffer Fetch
EmuCore/GS/ForceMaliFramebufferFetch     — Force Mali Framebuffer Fetch
EmuCore/GS/DisableSwapChainPreRotation   — Disable Swapchain Pre-Rotation
EmuCore/GS/UseBlitSwapChain              — Use Blit Swapchain
EmuCore/GS/linear_present_mode           — Linear Present Mode
EmuCore/GS/VsyncEnable                   — VSync Enable
EmuCore/GS/VsyncQueueSize                — VSync Queue Size (2/3)
EmuCore/GS/SyncToHostRefreshRate         — Sync to Host Refresh Rate
EmuCore/GS/FrameLimitEnable              — Frame Limiter Enable
EmuCore/GS/FramerateNTSC                 — NTSC Framerate (59.94)
EmuCore/GS/FrameratePAL                  — PAL Framerate (50.00)
EmuCore/GS/GSBackThreadMode              — GS Back Thread: 0=Off, 1=Auto, 2=Force
EmuCore/GS/HWSpinCPUForReadbacks         — CPU Spin for Readbacks
EmuCore/GS/HWSpinGPUForReadbacks         — GPU Spin for Readbacks
EmuCore/GS/HWDownloadMode                — HW Download Mode
EmuCore/GS/HWROV                         — Rasterizer Order Views
EmuCore/GS/HWAA1                         — Hardware AA Level 1
EmuCore/GS/HWAccurateAlphaTest           — Accurate Alpha Test
EmuCore/GS/AccurateBlendingUnit          — Accurate Blending Unit
EmuCore/GS/DisableShaderCache            — Disable Shader Cache
EmuCore/GS/DeinterlaceMode               — Deinterlace: "Auto", "Bob", "Weave", "Off"
EmuCore/GS/FMVAspectRatioSwitch          — FMV Aspect Ratio Switch
EmuCore/GS/CropTop / CropBottom / CropLeft / CropRight — Overscan Cropping
EmuCore/GS/DisableVertexShaderExpand     — Disable Vertex Shader Expand
EmuCore/GS/TextureInsideRt               — Texture Inside Render Target
```

### 2.4 User Hacks (Compatibility)
```
EmuCore/GS/UserHacks_BilinearHack
EmuCore/GS/UserHacks_SkipDraw_Start / End
EmuCore/GS/UserHacks_CPUCLUTRender
EmuCore/GS/UserHacks_DrawBuffering
EmuCore/GS/UserHacks_ReadTCOnClose
EmuCore/GS/UserHacks_AutoFlushLevel
EmuCore/GS/UserHacks_align_sprite_X
EmuCore/GS/UserHacks_native_scaling
EmuCore/GS/UserHacks_HalfPixelOffset
EmuCore/GS/UserHacks_Limit24BitDepth
EmuCore/GS/UserHacks_TextureInsideRt
EmuCore/GS/UserHacks_merge_pp_sprite
EmuCore/GS/UserHacks_CPUSpriteRenderBW
EmuCore/GS/UserHacks_CPU_FB_Conversion
EmuCore/GS/UserHacks_GPUTargetCLUTMode
EmuCore/GS/UserHacks_NativePaletteDraw
EmuCore/GS/UserHacks_CPUSpriteRenderLevel
EmuCore/GS/UserHacks_DisableRenderFixes
EmuCore/GS/UserHacks_DisableDepthSupport
EmuCore/GS/UserHacks_round_sprite_offset
EmuCore/GS/UserHacks_DisablePartialInvalidation
EmuCore/GS/UserHacks_Disable_Safe_Features
EmuCore/GS/UserHacks_EstimateTextureRegion
EmuCore/GS/UserHacks_ForceEvenSpritePosition
EmuCore/GS/UserHacks_TCOffsetX / Y
```

### 2.5 Gamefixes (Per-Game)
```
EmuCore/Gamefixes/InstantDMAHack
EmuCore/Gamefixes/VUOverflowHack
EmuCore/Gamefixes/FullVU0SyncHack
EmuCore/Gamefixes/DMABusyHack
EmuCore/Gamefixes/EETimingHack
EmuCore/Gamefixes/GIFFIFOHack
EmuCore/Gamefixes/GoemonTlbHack
EmuCore/Gamefixes/IbitHack
EmuCore/Gamefixes/OPHFlagHack
EmuCore/Gamefixes/SkipMPEGHack
EmuCore/Gamefixes/VIF1StallHack
EmuCore/Gamefixes/VUSyncHack
EmuCore/Gamefixes/VuAddSubHack
EmuCore/Gamefixes/XgKickHack
EmuCore/Gamefixes/BlitInternalFPSHack
EmuCore/Gamefixes/SoftwareRendererFMVHack
```

### 2.6 Global Feature Toggles
```
EmuCore/EnableCheats              — Enable PNACH Cheats
EmuCore/EnablePatches             — Enable Game Patches
EmuCore/EnableWideScreenPatches   — Enable Widescreen Patches
EmuCore/EnableGameFixes           — Enable Gamefixes Globally
EmuCore/EnableFastBoot            — Fast Boot (Skip BIOS Animation)
EmuCore/EnableNoInterlacingPatches— No-Interlace Patches
EmuCore/EnablePINE                — PINE Enhancements
EmuCore/PINESlot                  — PINE Slot Index
EmuCore/AutoTune                  — Auto-Tune Settings
EmuCore/HostFs                    — Host Filesystem Access
```

---

## 3. Game Library / Store — NO BUILT-IN ROM STORE

**ARMSX2 does NOT have a built-in ROM store / browser / downloader.**

### What it DOES have:
| Feature | Implementation |
|---------|----------------|
| **Local Library** | Scans storage for: `.iso`, `.bin`, `.chd`, `.cso`, `.zso`, `.gz`, `.elf`, `.cue`, `.img`, `.mdf`, `.nrg`, `.isz`, `.dax`, `.ciso`, `.cdi`, `.ps2` |
| **Online Icons** | Downloads game cover art / save icons from their server (anonymous, powers "Popular Today") |
| **Texture Packs** | Catalog of HD texture packs (`.slangp` presets) — downloads from GitHub |
| **Controller Skins** | Touch gamepad skins — built-in + custom from GitHub (`bagasromadon/ARMSX2-CustomControllerSkins`) |
| **Cheats/Patches** | Loads databases from GitHub (see §5) |
| **RetroAchievements** | Full integration with retroachievements.org (login, hardcore mode, leaderboards) |
| **Vulkan Drivers** | Auto-downloads GPU-specific drivers (Turnip, Mali, Exynos, Adreno) |

### What it does NOT have:
- ❌ ROM site browser (gameroms, coolrom, vimm, cdromance, myrient, archive.org)
- ❌ Built-in game downloader
- ❌ Game marketplace/store

---

## 4. Network / GitHub API Endpoints

| Purpose | URL |
|---------|-----|
| **Core Updates** | `https://api.github.com/repos/ARMSX2/ARMSX2/releases?per_page=20` |
| **PCSX2 Source** | `https://api.github.com/repos/Gabominated/PCSX2/git/trees/main?recursive=1` |
| **PCSX2 Patches** | `https://api.github.com/repos/PCSX2/pcsx2_patches/git/trees/main?recursive=1` |
| **Cheats DB** | `https://api.github.com/repos/XiGuanChi/PCSX2-CheatsDB/git/trees/main?recursive=1` |
| **PNACH Cheats** | `https://api.github.com/repos/shadowninja826/pcsx2_pnach_cheats/git/trees/main?recursive=1` |
| **Cheats Collection** | `https://api.github.com/repos/xs1l3n7x/pcsx2_cheats_collection/git/trees/main?recursive=1` |
| **Adreno Drivers** | `https://api.github.com/repos/K11MCH1/AdrenoToolsDrivers/releases` |
| **Turnip (Mali)** | `https://api.github.com/repos/MrPurple666/purple-turnip/releases` |
| **Exynos Drivers** | `https://api.github.com/repos/WearyConcern1165/ExynosTools/releases` |
| **Controller Skins** | `https://api.github.com/repos/bagasromadon/ARMSX2-CustomControllerSkins/git/trees/main?recursive=1` |
| **Overlays** | `https://api.github.com/repos/libretro/common-overlays/git/trees/master?recursive=1` |
| **RetroAchievements** | `retroachievements.org` (REST API) |

---

## 5. Save / Memory System

| Component | Details |
|-----------|---------|
| **Memory Cards** | Virtual PS2 memcards (`.ps2` files), per-slot, per-game |
| **Save States** | 10 slots (0-9), auto-save interval configurable |
| **Online Icons** | Fetches cover art from memcard `icon.sys`, disc, or online DB |
| **Memcard Covers** | Custom covers for memory card browser |
| **Ps2IconSys** | Parses `icon.sys` from disc/memcard for game metadata |

---

## 6. Input / Controller System

| Class | Purpose |
|-------|---------|
| `PadRouter` | Routes input: Physical / Virtual / USB / HID / Touch |
| `UsbRumble` | Force Feedback for USB/HID gamepads |
| `TouchControls` | Fully customizable touch overlays (profiles, opacity, size) |
| `GunBlockers` | Touch blocking for lightgun games |
| `Multitap` | 4+ controller support |
| `UsbPadTakeover` | Claims USB HID devices for exclusive use |

---

## 7. Native Libraries (arm64-v8a split APK)

| Library | Size | Purpose |
|---------|------|---------|
| `libpcsx_rearmed_libretro_android.so` | 1.5 MB | PS1 libretro core |
| `libgenesis_plus_gx_libretro_android.so` | 11 MB | Sega MD libretro core |
| `libfceumm_libretro_android.so` | 2.9 MB | NES libretro core |
| `libppsspp_libretro_android.so` | 22 MB | PSP libretro core |
| `libcitra_libretro_android.so` | 32 MB | 3DS libretro core |
| `libmupen64plus_next_gles3_libretro_android.so` | 6.2 MB | N64 libretro core |
| `libdesmume_libretro_android.so` | 3.4 MB | NDS libretro core |
| `libmgba_libretro_android.so` | 2.5 MB | GBA libretro core |
| `libsnes9x_libretro_android.so` | 3.0 MB | SNES libretro core |
| `libfbneo_libretro_android.so` | 63 MB | Arcade libretro core |
| `libmame2003_plus_libretro_android.so` | 39 MB | MAME libretro core |
| `libemucore.so` | 31 MB | LibretroDroid core |
| `liblibretrodroid.so` | 1.9 MB | LibretroDroid bridge |
| `libarmsx2_discord.so` | 457 KB | Discord Rich Presence |
| `libhook_impl.so` / `libmain_hook.so` / `libfile_redirect_hook.so` | ~4 KB each | Runtime hooking |
| `libGLESv2_angle.so` / `libEGL_angle.so` | 6.3 MB / 311 KB | ANGLE GL→Vulkan |
| `libshaderc_shared.so` | 6.5 MB | Shader compiler (SPIR-V) |
| `libSPIRV-Tools-shared.so` | 2.6 MB | SPIR-V tools |
| `liblibrashader_capi.so` | 10 MB | Slang shader runtime |
| `libdiscord_partner_sdk.so` | 8.6 MB | Discord SDK |

**NOTICE:** `libpcsx2.so` is **NOT bundled** — downloaded at runtime from GitHub releases.

---

## 8. Settings Categories (UI)

From `SettingsCategory` enum:
- `RendererBackend` — Vulkan/OpenGL/Software, ANGLE, GPU Profile
- `ResolutionScaling` — Internal Resolution, Upscaler, FSR/CAS, Anisotropy
- `TextureFiltering` — Filter, Mipmap, HW Mipmap, ShadeBoost
- `ShaderChain` — Presets, Parameters, TV Shader, Slang Shaders
- `FrameLimiting` — VSync, Frame Limit, NTSC/PAL Rate, GSBackThread
- `Speedhacks` — EE Cycle Rate, VU Cycle Stealing, MTVU, Fast CDVD, IOP Thread
- `Gamefixes` — Per-game hacks, Skip MPEG, VU Overflow, DMA Hacks
- `CheatsPatches` — PNACH, Widescreen Patches, Game Patches
- `MemoryCards` — Slots, Online Icons, Covers, Auto-save
- `SaveStates` — Slots, Auto-save Interval, Compression
- `Controller` — Pad Router, USB Rumble, Touch Layouts, Multitap
- `Audio` — SPU2 Settings, Latency, Interpolation
- `Display` — Aspect Ratio, Crop, Orientation, Integer Scaling
- `OSD` — FPS, Frame Times, CPU/GPU Stats, Resolution, Version
- `Advanced` — AutoTune, PINE, HostFS, Shader Cache, Debug

---

## 9. Key Differences vs IGRUXA (Current)

| Aspect | IGRUXA (Now) | ARMSX2 |
|--------|--------------|--------|
| **PS2 Core** | `pcsx_rearmed` (PS1 libretro core) | **Native PCSX2** (full port) |
| **Renderer** | OpenGL ES (libretro) | **Vulkan + ANGLE** |
| **GPU Drivers** | System only | **Custom Turnip/Mali/Exynos** |
| **Upscaling** | Basic xBR/HQ (custom `libigruxa_upscale.so`) | **FSR, CAS, Anime4K, xBR, Integer** |
| **Speedhacks** | None | **Full PCSX2 speedhack suite** |
| **Gamefixes** | None | **20+ per-game fixes** |
| **Cheats** | Basic | **PNACH + Widescreen + Patches** |
| **Savestates** | Libretro slots | **Native + Auto-save + Compression** |
| **Touch Controls** | Basic overlay | **Full profile system + Gun blocker** |
| **Achievements** | None | **RetroAchievements (Hardcore/Leaderboards)** |
| **Texture Packs** | None | **HD Texture Replacement (Slang)** |
| **Online Data** | None | **Icons, Covers, Popular Today** |

---

## 10. Integration Roadmap for IGRUXA

### Phase 1: Core Replacement (Critical)
- [ ] Download `libpcsx2.so` from ARMSX2 releases
- [ ] Replace `pcsx_rearmed` with PCSX2 native core
- [ ] Implement Vulkan renderer bridge (SDL3 → PCSX2 GS)
- [ ] Add ANGLE fallback for non-Vulkan devices

### Phase 2: Settings Port (High)
- [ ] Port all `EmuCore/GS/*` settings to IGRUXA UI
- [ ] Port `EmuCore/Speedhacks/*` menu
- [ ] Port `EmuCore/Gamefixes/*` per-game DB
- [ ] Add `EmuCore/EnableCheats/Patches/WideScreenPatches`

### Phase 3: Features (Medium)
- [ ] Auto-download GPU drivers (Turnip/Mali/Exynos)
- [ ] Texture Pack support (Slang `.slangp`)
- [ ] RetroAchievements integration
- [ ] Online Icons / Covers
- [ ] Save State compression + auto-save

### Phase 4: Polish (Nice)
- [ ] Touch control profiles (PadRouter port)
- [ ] USB Rumble / HID takeover
- [ ] Shader Chain / TV Shader
- [ ] PINE Enhancements
- [ ] AutoTune (ML-based settings)

---

## 11. Next Research Steps

1. **Download actual `libpcsx2.so`** from ARMSX2 GitHub releases and inspect exports
2. **Extract default values** for all `EmuCore/*` settings (from `Settings` data class)
3. **Analyze SDL3 bridge** — how Java ↔ Native communication works
4. **Check GameDB format** — per-game config storage (JSON/ProtoBuf)
5. **Inspect AutoTune logic** — how it selects settings per device/game
6. **Review shader chain format** — Slang preset structure

---

## 12. Settings Architecture (SettingsScope & Per-Game Overrides)

### 12.1 SettingsScope Enum
Three-tier settings hierarchy:
```
Global          — Default settings for all games without per-game config
PerGame         — Game-specific overrides (stored per serial/CRC)
ThisGame        — Runtime settings for currently running game
```

**Key strings found:**
- `ra.scope.global` — "Global settings: every game without its own follows these."
- `ra.scope.game` / `ra.scope.thisGame` — Per-game scope
- `ra.scope.useGlobal` — Fallback to global when per-game not set
- `useGlobalSettings` — Boolean flag in UI

### 12.2 Settings Data Class Structure
From `Lcom/armsx2/config/Settings;` constructor signature:
```kotlin
Settings(
    cpu: CpuSettings,
    frameLimit: FrameLimitSettings,
    audio: AudioSettings,
    emuCore: EmuCoreSettings,
    display: DisplaySettings,
    hwFixes: HwFixesSettings,
    output: OutputSettings,
    network: NetworkSettings,
    system: SystemSettings,
    graphics: GraphicsSettings,
    osd: OsdSettings
)
```

### 12.3 GameDbOverrides System
- **`GameDbOverrides$Entry`** — Per-game settings entry
- **`GameDbOverrides$Claims`** — What settings are overridden
- **`GameDbOverrides$EntryState`** — State: Default / Modified / Inherited
- **`GameDbOverridesKt`** — Helper functions
- **Storage:** `stagePerGameSettingsFile` — per-game INI/JSON files

### 12.4 Settings Categories (Config Classes)
| Config Class | EmuCore Keys Covered |
|--------------|---------------------|
| `EmuCoreSettings` | All `EmuCore/*` keys (CPU, GS, Speedhacks, Gamefixes, Feature toggles) |
| `GraphicsSettings` | Renderer, Resolution, Upscaling, Filtering, Shaders |
| `DisplaySettings` | Aspect Ratio, Crop, Orientation, Integer Scaling |
| `CpuSettings` | Recompiler options, Rounding modes, Extra Memory |
| `FrameLimitSettings` | VSync, Frame Limit, NTSC/PAL, GSBackThread |
| `HwFixesSettings` | User Hacks, HW Mipmap, Accurate Alpha/Blending |
| `AudioSettings` | SPU2, Latency, Interpolation |
| `SystemSettings` | FastBoot, BIOS, Memcards, HostFS, PINE |
| `NetworkSettings` | Dev9, Netplay (if implemented) |
| `OsdSettings` | OSD elements, Position, Scale, Color |
| `OutputSettings` | Video output, Recording, Streaming |

---

## 13. Default Values Inferred from UI Strings

| Setting | Likely Default | Evidence |
|---------|---------------|----------|
| `EmuCore/GS/Renderer` | `"Vulkan"` | Primary backend, "Vulkan only" descriptions |
| `EmuCore/GS/AndroidUseAngleOpenGL` | `false` | Opt-in for non-Adreno |
| `EmuCore/GS/AndroidGpuProfileOverride` | `"Auto"` | Profile override string |
| `EmuCore/GS/AspectRatio` | `"Auto"` | Most compatible |
| `EmuCore/GS/TextureUpscale` | `2x` | Balance quality/perf |
| `EmuCore/GS/Upscaler` | `"FSR"` | Modern default |
| `EmuCore/GS/MaxAnisotropy` | `4x` | Good quality/perf |
| `EmuCore/GS/TriFilter` | `true` | Standard |
| `EmuCore/GS/hw_mipmap` | `true` | Hardware supported |
| `EmuCore/GS/VsyncEnable` | `true` | Standard |
| `EmuCore/GS/FrameLimitEnable` | `true` | Standard |
| `EmuCore/GS/FramerateNTSC` | `59.94` | NTSC standard |
| `EmuCore/GS/FrameratePAL` | `50.00` | PAL standard |
| `EmuCore/GS/GSBackThreadMode` | `1` (Auto) | "Performance Cores" default |
| `EmuCore/Speedhacks/EECycleRate` | `0` (Off) | Conservative |
| `EmuCore/Speedhacks/EECycleSkip` | `0` (Off) | Conservative |
| `EmuCore/Speedhacks/vuThread` (MTVU) | `false` | Off by default |
| `EmuCore/Speedhacks/fastCDVD` | `true` | Safe speedup |
| `EmuCore/EnableCheats` | `false` | Opt-in |
| `EmuCore/EnablePatches` | `true` | Safe |
| `EmuCore/EnableWideScreenPatches` | `false` | Per-game |
| `EmuCore/EnableGameFixes` | `true` | Recommended |
| `EmuCore/EnableFastBoot` | `false` | Can break games |
| `EmuCore/EnableNoInterlacingPatches` | `false` | Per-game |
| `EmuCore/AutoTune` | `false` | Experimental |
| `EmuCore/HostFs` | `false` | Security |
| `EmuCore/EnablePINE` | `false` | Advanced |

---

*Generated from static analysis of `classes*.dex` strings in base.apk (ARMSX2 v8.0.1)*
*Last updated: 2026-12-18*
