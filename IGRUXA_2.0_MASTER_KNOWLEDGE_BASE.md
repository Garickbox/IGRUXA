# IGRUXA 2.0 — MASTER KNOWLEDGE BASE (Single Source of Truth)

> **Repository:** https://github.com/Garickbox/IGRUXA  
> **Workspace:** `IGRUXA` (primary) — `/data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429`  
> **Purpose:** Complete knowledge base for any AI to build IGRUXA 2.0 from scratch. Contains ALL research, specs, plans, and migration steps.  
> **Generated:** Consolidated from README.md, IGRUXA_2.0_FORK_ARMSX2_TV_STREAMING.md, IGRUXA2_INTEGRATION_PLAN.md, ARMSX2_RESEARCH.md, and migration guide.

---

# TABLE OF CONTENTS

1. [PROJECT OVERVIEW](#1-project-overview)
2. [ARMSX2 v8.0.1 TECHNICAL RESEARCH (Complete Kernel/Engine Specs)](#2-armsx2-v801-technical-research-complete-kernelengine-specs)
3. [IGRUXA 2.0 TECHNICAL SPECIFICATION](#3-igruxa-20-technical-specification)
4. [INTEGRATION PLAN & STATUS](#4-integration-plan--status)
5. [MIGRATION EXECUTION GUIDE (6 Phases)](#5-migration-execution-guide-6-phases)
6. [CRITICAL CONSTRAINTS & RULES](#6-critical-constraints--rules)
7. [FILE PATHS & QUICK REFERENCE](#7-file-paths--quick-reference)

---

# 1. PROJECT OVERVIEW

## 1.1 What is IGRUXA 2.0?

**IGRUXA 2.0** — Unified retro gaming console app (Phone = Server → TV = Client) combining:

| System | Core | Features |
|--------|------|----------|
| **PlayStation 2** | **Native PCSX2** (`libpcsx2.so`) — NOT libretro | Vulkan renderer, GPU driver auto-download, SDL3 bridge |
| **PlayStation 1** | Libretro `pcsx_rearmed` | Auto-BIOS/HLE, DualShock, multi-disc (.m3u/.chd/.pbp/.cue/.bin/.zip) |
| **Sega Mega Drive / Master System** | Libretro `genesis_plus_gx` | Includes **Hollow Knight: Crossroads 16-Bit** port |
| **NES / Dendy (8-bit)** | Libretro `fceumm` | Native xBR/HQ 4-thread upscaler `libigruxa_upscale.so` |
| **PSP / 3DS / N64 / etc.** | Libretro cores (bundled) | ppsspp, citra, mupen64plus_next, mgba, snes9x, melonds, fbneo, mame2003_plus, etc. |

## 1.2 Architecture: Phone (Server) → TV (Client)

```
📱 PHONE (Server)                                    📺 TV (Client)
┌─────────────────────────────────────────────────┐  ┌─────────────────────────┐
│  Native PCSX2 (libpcsx2.so)                     │  │  Leanback TV App      │
│  Libretro: PS1 / Sega / NES / PSP / 3DS / ...   │  │  H.264 HW Decoder     │
│  H.264 HW Encoder (MediaCodec)                  │──▶│  Opus/PCM Audio Dec   │
│  WebRTC / UDP Transport                         │  │  TV Daisy Menu (OK)   │
│  Port Manager (Port 1 Lock)                     │  │  NO GAMEPAD!          │
│  BT/USB/Touch геймпады (Port 1)                 │  │  Remote = Nav/Exit    │
│  Daisy Menu (OK = «Ромашка»)                    │  └─────────────────────────┘
└─────────────────────────────────────────────────┘
```

**Key Principle:** ALL input logic on Phone. TV = "dumb monitor" with WebRTC decoder.

## 1.3 Killer Features (Ported from IGRUXA 1.x)

1. **Port 1 Priority** — 4 modes, physical gamepad never displaced by virtual
2. **PS1 BIOS Manager** — HLE, MD5 verify, import, download
3. **Daisy Quick Menu** — OK = «Ромашка» (filter/aspect live), Compose
4. **GameCatalogClient** — 284 games, GitHub + GameROMs.ru parser

## 1.4 Repository Structure

```
/data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429/
├── app/                          # OLD IGRUXA 1.x (XML UI, DO NOT TOUCH)
├── catalog/                      # Game catalog JSON + client
├── igruxa2/                      # SUBMODULE (target: ARMSX2 fork)
│   └── platforms/android/app/    # ← MAIN WORK HERE
├── igruxa2_restore/              # FULL ARMSX2 v8.0.1 SOURCE (com.armsx2)
├── .github/workflows/build.yml   # CI: builds Phone APK + TV APK
├── README.md                     # Project overview
├── IGRUXA_2.0_FORK_ARMSX2_TV_STREAMING.md  # Full tech spec (1380 lines)
├── IGRUXA2_INTEGRATION_PLAN.md   # Integration plan (171 lines)
├── ARMSX2_RESEARCH.md            # ARMSX2 reverse-engineering (461 lines)
└── IGRUXA_2.0_MASTER_KNOWLEDGE_BASE.md     # THIS FILE
```

---

# 2. ARMSX2 v8.0.1 TECHNICAL RESEARCH (Complete Kernel/Engine Specs)

> **Source:** `/storage/emulated/0/Aether/ps2-extracted/` (split APK: base + arm64-v8a + ru + xxhdpi)  
> **Package:** `com.m32bit.videogames` | **Version:** 8.0.1 (versionCode 801) | **minSdk:** 26 | **targetSdk:** 36

## 2.1 Architecture Overview

| Component | Implementation |
|-----------|----------------|
| **Core** | **Native PCSX2 port** (NOT libretro) — `libpcsx2.so` downloaded at runtime from GitHub releases |
| **Renderer** | **Vulkan** (primary) + **OpenGL via ANGLE** (GL→Vulkan translation) |
| **GPU Drivers** | Auto-downloads optimized **Turnip (Adreno)**, **Mali (Panfrost/Valhall)**, **Exynos (Xclipse)**, **PowerVR** Vulkan ICDs |
| **Native Bridge** | **SDL3** — `nativeInitMainThread`, `nativeRunMain`, `nativeSetupJNI`, `nativePause`, `nativeResume`, `nativeQuit` |
| **Hook Libraries** | `libarmsx2_discord.so`, `libhook_impl.so`, `libmain_hook.so`, `libfile_redirect_hook.so`, `libgsl_alloc_hook.so` |
| **Libretro Cores (bundled)** | fceumm, genesis_plus_gx, pcsx_rearmed, ppsspp, citra, mupen64plus_next, stella, desmume, mgba, snes9x, melonds, dosbox_pure, fbneo, mame2003_plus, gambatte, handy, mednafen_*, prosystem, stella, etc. |

## 2.2 PCSX2 Core Settings (EmuCore/) — COMPLETE LIST FROM STRINGS

### 2.2.1 CPU / Recompiler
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

### 2.2.2 Speedhacks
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

### 2.2.3 GS / Graphics (Renderer)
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
```

### 2.2.4 Audio / SPU2
```
EmuCore/SPU2/Interpolation               — SPU2 Interpolation: "None", "Linear", "Cosine", "Hermite"
EmuCore/SPU2/EnableTimeStretching        — Time Stretching (sync audio to video)
EmuCore/SPU2/Volume                      — Master Volume (0.0-2.0)
EmuCore/SPU2/EnableSurround              — Surround Sound
EmuCore/SPU2/OutputMode                  — Output Mode: "Stereo", "Surround"
```

### 2.2.5 Game Fixes / Patches / Cheats
```
EmuCore/EnableCheats                     — Enable Cheats (PNACH)
EmuCore/EnablePatches                    — Enable Game Patches
EmuCore/EnableWideScreenPatches          — Widescreen Patches
EmuCore/EnableGameFixes                  — Game Fixes (per-game hacks)
EmuCore/EnableFastBoot                   — Fast Boot (skip BIOS)
EmuCore/EnableNoInterlacingPatches       — No Interlacing Patches
EmuCore/AutoTune                         — Auto-Tune Settings (Experimental)
EmuCore/HostFs                           — Host File System Access
EmuCore/EnablePINE                       — PINE (Advanced)
```

### 2.2.6 Memory Cards / Devices
```
EmuCore/MemoryCard/Slot1/Enable          — Slot 1 Enabled
EmuCore/MemoryCard/Slot1/Filename        — Slot 1 Filename
EmuCore/MemoryCard/Slot2/Enable          — Slot 2 Enabled
EmuCore/MemoryCard/Slot2/Filename        — Slot 2 Filename
EmuCore/USB/Enable                       — USB Support
EmuCore/USB/MassStorage/Enable           — USB Mass Storage
EmuCore/USB/KeyboardMouse/Enable         — USB Keyboard/Mouse
```

### 2.2.7 Network / Online
```
EmuCore/Network/Enable                   — Network Adapter (DEV9)
EmuCore/Network/MACAddress               — MAC Address
EmuCore/Network/UseDHCP                  — Use DHCP
EmuCore/Network/IPAddress                — Static IP
EmuCore/Network/Netmask                  — Netmask
EmuCore/Network/Gateway                  — Gateway
EmuCore/Network/DNS                      — DNS
```

## 2.3 PCSX2 Default Settings (Inferred from strings)

| Setting | Likely Default | Evidence |
|---------|---------------|----------|
| `EmuCore/GS/Renderer` | `"Vulkan"` | Primary backend |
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

## 2.4 Native Libraries (from APK analysis)

| Library | Purpose |
|---------|---------|
| `libpcsx2.so` | Main PCSX2 engine (downloaded at runtime) |
| `libarmsx2_discord.so` | Discord Rich Presence (REMOVE) |
| `libhook_impl.so` | Hook implementation |
| `libmain_hook.so` | Main hook |
| `libfile_redirect_hook.so` | File redirect hook |
| `libgsl_alloc_hook.so` | GSL allocation hook |
| `libSDL3.so` | SDL3 (bridge) |
| `libvulkan.so` | Vulkan loader |
| `libigruxa_upscale.so` | **OUR** native upscaler (xBR/HQ 4-thread) |

## 2.5 Libretro Cores Bundled (confirmed in APK)

```
fceumm_libretro_android.so           — NES / Dendy
genesis_plus_gx_libretro_android.so  — Sega MD/MS/GG/SG
pcsx_rearmed_libretro_android.so     — PS1
ppsspp_libretro_android.so           — PSP
citra_libretro_android.so            — 3DS
mupen64plus_next_libretro_android.so — N64
stella_libretro_android.so           — Atari 2600
desmume_libretro_android.so          — NDS
mgba_libretro_android.so             — GBA
snes9x_libretro_android.so           — SNES
melonds_libretro_android.so          — NDS (alt)
dosbox_pure_libretro_android.so      — DOS
fbneo_libretro_android.so            — Arcade (NeoGeo, CPS, etc.)
mame2003_plus_libretro_android.so    — MAME 2003+
gambatte_libretro_android.so         — GB/GBC
handy_libretro_android.so            — Lynx
mednafen_*_libretro_android.so       — PCE, PC-FX, Saturn, etc.
prosystem_libretro_android.so        — Atari 7800
```

## 2.6 Java/Kotlin Package Structure (com.armsx2)

```
com.armsx2/
├── arcade/           # Arcade/MAME/FBNeo UI
├── bugreport/        # Crash reporting
├── config/           # Settings/Preferences (EmuCore keys)
├── data/             # Database, repositories
├── discord/          # Discord SDK (REMOVE)
├── ext/              # Extensions
├── i18n/             # Localization
├── input/            # Controller handling
├── memcard/          # Memory card management
├── navigation/       # Navigation graph
├── remoteplay/       # Remote Play (WebRTC) — KEEP + EXTEND for TV
├── runtime/          # Core runtime, core downloader
├── ui/               # Compose UI (Material3, animated backgrounds)
│   ├── components/
│   ├── screens/
│   ├── tv/           # Leanback TV UI (TvClientActivity exists!)
│   └── themes/
├── AchievementsProgress.kt
├── AppDataCopy.kt
├── BackupManager.kt
├── BatteryWatcher.kt
├── BiosInfo.kt
├── BootIntro.kt
├── BootSplashActivity.kt
├── ControllerSkinStore.kt
├── CoverRegionIndex.kt
├── CustomDriver.kt
├── DeviceTier.kt
├── DiscIdentity.kt
├── DiscordPresence.kt      # REMOVE
├── DriverUpdateOffer.kt
├── EmuState.kt
├── GameInfo.kt
├── GameSettingsFiles.kt
├── GpuInfo.kt
├── HomeShortcuts.kt
├── LaunchExtras.kt
├── LegacyGpuCache.kt
├── LibraryMusic.kt
├── Main.kt                 # Entry point
├── MemoryCardBackup.kt
├── MenuSfx.kt
├── News.kt
├── OverlayRepo.kt
├── Pasx2Application.kt     # Application class
├── PatchRepo.kt
├── PauseMusic.kt
├── PlayTime.kt
├── QuickLoadSetup.kt
├── RaLibrary.kt
├── RetroAchievementsHostOverrideReceiver.java
├── Screenshots.kt
├── SecondScreen.kt         # HDMI/DisplayPort second screen
├── SecondScreenTiles.kt
├── ShaderIndex.kt
├── ShaderParams.kt
├── ShaderRepo.kt
├── SkinRepo.kt
├── TarTextureExtractor.kt
├── TextureArchivePath.kt
├── TextureCatalog.kt
├── TexturePackInstaller.kt
├── TexturePackInstallState.kt
├── Thermals.kt
└── ZstdInputStream.kt
```

## 2.7 Key ARMSX2 Classes for TV Streaming (Already Exist!)

| Class | Purpose | Action |
|-------|---------|--------|
| `remoteplay/RemotePlayHost.kt` | WebRTC host (phone side) | **EXTEND** for TV streaming |
| `remoteplay/TvProtocol.kt` | TV signaling protocol | **USE** |
| `remoteplay/PairingScreen.kt` | QR pairing screen | **USE** |
| `remoteplay/QRCodeGenerator.kt` | QR code generation | **USE** |
| `ui/tv/TvClientActivity.kt` | Leanback TV client | **USE + EXTEND** |
| `SecondScreen.kt` | HDMI/DisplayPort output | Reference for TV output |
| `input/` | Controller handling | Reference for Port 1 |

---

# 3. IGRUXA 2.0 TECHNICAL SPECIFICATION

## 3.1 Project Codename & Base

- **Codename:** IGRUXA 2.0 "Unified Console Server"
- **Base:** ARMSX2 v8.0.1 (`com.m32bit.videogames`) — Native PCSX2 + LibretroDroid multi-system
- **Goal:** Single app (Phone = Server) → TV (Client) streaming 60 FPS H.264 + Audio + Gamepad back-channel
- **UI Strategy:** Adopt ARMSX2's Jetpack Compose UI (Material3, animated backgrounds, themes) — discard old IGRUXA XML UI
- **Controller Stack:** Port IGRUXA's superior controller pairing / Port 1 switching / BT/USB/HID / Touch profiles

## 3.2 Architecture Diagram

```
┌─────────────────────────────────────────────────────────────────────┐
│                        IGRUXA 2.0 (PHONE)                           │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐  ┌───────────┐  │
│  │  PCSX2      │  │  Libretro   │  │  Libretro   │  │  Libretro │  │
│  │  (Native)   │  │  (PS1)      │  │  (Sega)     │  │  (NES+)   │  │
│  │  libpcsx2.so│  │  pcsx_rearmed│ │  genesis_gx │  │  fceumm   │  │
│  └──────┬──────┘  └──────┬──────┘  └──────┬──────┘  └─────┬─────┘  │
│         │                │                │                │        │
│         └────────────────┼────────────────┼────────────────┘        │
│                          ▼                                           │
│              ┌───────────────────────┐                               │
│              │   Frame Provider      │  (GL Surface / Vulkan Image)  │
│              │   (Common Interface)  │                               │
│              └───────────┬───────────┘                               │
│                          │                                           │
│         ┌────────────────┼────────────────┐                          │
│         ▼                ▼                ▼                          │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐                  │
│  │ H.264       │  │ Audio       │  │ Input       │                  │
│  │ Encoder     │  │ Encoder     │  │ Back-Channel│                  │
│  │ (MediaCodec)│  │ (Opus/PCM)  │  │ (DataCh)    │                  │
│  └──────┬──────┘  └──────┬──────┘  └──────┬──────┘                  │
│         │                │                │                          │
│         └────────────────┼────────────────┘                          │
│                          ▼                                           │
│              ┌───────────────────────┐                               │
│              │   WebRTC Transport    │  (PeerConnection + DataCh)    │
│              │   (UDP/ICE/STUN)      │                               │
│              └───────────┬───────────┘                               │
│                          │                                           │
│                          ▼                                           │
│              ┌───────────────────────┐                               │
│              │   mDNS Discovery      │  (_igruxa2._tcp.local.)       │
│              │   + QR Pairing        │                               │
│              └───────────────────────┘                               │
└─────────────────────────────────────────────────────────────────────┘
                              │
                              ▼ (WiFi / LAN)
┌─────────────────────────────────────────────────────────────────────┐
│                        IGRUXA 2.0 (TV CLIENT)                       │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐                  │
│  │ H.264       │  │ Audio       │  │ Input       │                  │
│  │ Decoder     │  │ Decoder     │  │ Forwarder   │  (TV Remote only)│
│  │ (MediaCodec)│  │ (Opus/PCM)  │  │ (DataCh)    │                  │
│  └──────┬──────┘  └──────┬──────┘  └──────┬──────┘                  │
│         │                │                │                          │
│         └────────────────┼────────────────┘                          │
│                          ▼                                           │
│              ┌───────────────────────┐                               │
│              │   Leanback UI         │  (BrowseSupportFragment)      │
│              │   + TV Daisy Overlay  │  (OK on remote = Romashka)    │
│              └───────────────────────┘                               │
└─────────────────────────────────────────────────────────────────────┘
```

## 3.3 Module Structure (igruxa2/)

```
igruxa2/
├── platforms/android/app/src/main/java/com/garickbox/igruxa2/
│   ├── bios/                    # PS1 BIOS Manager (PORTED)
│   │   ├── BiosManager.kt
│   │   └── BiosManagerScreen.kt
│   ├── catalog/                 # Game Catalog (PORTED)
│   │   ├── GameCatalogClient.kt
│   │   └── GameCatalogScreen.kt
│   ├── input/                   # Port 1 Priority (PORTED)
│   │   ├── Port1Priority.kt
│   │   ├── PadRouter.kt
│   │   └── PadTab.kt
│   ├── remoteplay/              # TV Streaming (EXTENDED from ARMSX2)
│   │   ├── RemotePlayHost.kt
│   │   ├── TvProtocol.kt
│   │   ├── PairingScreen.kt
│   │   └── QRCodeGenerator.kt
│   ├── ui/
│   │   ├── DaisyQuickMenuOverlay.kt    # Compose Romashka (PORTED)
│   │   ├── tv/
│   │   │   ├── TvClientActivity.kt     # Leanback TV Client
│   │   │   ├── TvDaisyOverlay.kt       # TV Romashka (remote OK)
│   │   │   └── TvInputHandler.kt       # TV remote handling
│   │   └── ... (ARMSX2 Compose UI)
│   ├── runtime/                 # Core downloader, emulator launcher
│   └── ... (ARMSX2 packages renamed)
├── platforms/android/app/src/main/assets/
│   ├── catalog/games.json       # 284 games (PORTED)
│   └── ...
├── platforms/android/app/src/main/cpp/
│   ├── CMakeLists.txt
│   └── igruxa_upscale.cpp       # Native xBR/HQ 4-thread upscaler
└── platforms/android/app/build.gradle.kts
```

## 3.4 TV Streaming Technical Specs

| Parameter | Value |
|-----------|-------|
| **Video** | H.264 Hardware Encoder (Phone) → Hardware Decoder (TV) |
| **Audio** | Opus (DataChannel) или PCM (WiFi) |
| **Input** | Только на телефоне (BT/USB/тач) |
| **Discovery** | mDNS (NSD) — `_igruxa2._tcp.local.` |
| **Pairing** | QR код с connection string |
| **Latency target** | < 50ms glass-to-glass |
| **Bitrate** | WiFi: 30-50 Mbps, Online: 8-15 Mbps |
| **TV UI** | Leanback (`BrowseSupportFragment`), TV Daisy Overlay |
| **TV Remote** | DPAD = navigation, OK = Daisy, BACK = exit/disconnect |

## 3.5 Connection String Format (QR Code)

```
igruxa2://<phone_ip>:<port>?token=<base64_token>&mode=tv
```

Example: `igruxa2://192.168.1.42:8888?token=a1b2c3d4&mode=tv`

## 3.6 Launch Criteria (Definition of Done)

| Criterion | Target |
|-----------|--------|
| **PS2 Native Boot** | > 95% compatibility (test top 100 PS2 games) |
| **Stream Latency** | < 50 ms (Phone → TV, glass-to-glass) |
| **Stream Stability** | > 2 hours continuous @ 1080p60, no frame drops |
| **Audio Sync** | < 10 ms drift over 1 hour |
| **Controller Latency** | < 15 ms (TV gamepad → Core) |
| **Discovery Success** | > 99% on same WiFi subnet |
| **Pairing Success** | > 95% QR scan first try |
| **Battery Life** | > 2.5 hours streaming (Phone), > 4 hours (TV) |
| **Thermal** | No throttling < 40°C sustained (Snapdragon 8 Gen 2+) |
| **APK Size** | < 150 MB (Phone), < 30 MB (TV Client) |
| **Cold Start** | < 3 s to Library screen |
| **Game Launch** | < 5 s (PS2), < 2 s (Libretro) |

---

# 4. INTEGRATION PLAN & STATUS

## 4.1 Architectural Decision

| Role | Device | What it does |
|------|--------|--------------|
| **Server** | 📱 **Phone** | Emulation (PCSX2 + Libretro), WebRTC encoding, gamepad (BT/USB/touch) |
| **Client** | 📺 **TV** | Only video decoding (H.264) + screen output. **NO GAMEPAD ON TV.** |

> **Key Principle:** All input logic on Phone. TV = "dumb monitor" with WebRTC decoder.

## 4.2 Completed (Ported to igruxa2/)

| # | Feature | Source (`app/`) | Destination (`igruxa2/`) | Commit |
|---|---------|----------------|--------------------------|--------|
| 1 | **Port 1 Priority** (4 modes) | `core/HardwareControllerConfig.kt` | `input/Port1Priority.kt` + `PadRouter.kt` + `PadTab.kt` | `ca0a394` |
| 2 | **PS1 BIOS Manager** (HLE, MD5, import, download) | `core/BiosManager.kt` | `bios/BiosManager.kt` + `BiosManagerScreen.kt` | `d2f8565` |
| 3 | **Daisy Quick Menu** (OK = Romashka) | `ui/DaisyQuickMenuOverlay.kt` (View) | `ui/DaisyQuickMenuOverlay.kt` (Compose) + hotkey `DAISY_MENU` | `9ba2f52` |
| 4 | **GameCatalogClient** (284 games, GitHub) | `catalog/GameCatalogClient.kt` | `catalog/GameCatalogClient.kt` + `assets/catalog/games.json` | `b1ef2f3` |

**All commits in `origin/main`.**

## 4.3 Removed from Donor (ARMSX2)

| Component | Reason |
|-----------|--------|
| Discord Presence / Discord SDK | Paid, closed, not needed |
| Lobby Service (`RemotePlayLobby`) | Depends on their server → replace with QR + mDNS |
| Firebase / Play Services / Analytics | Trackers, ads |
| In-app purchases / Donations | Not our model |
| Proprietary signaling | Clean WebRTC + STUN |

## 4.4 TV Streaming Implementation Status

| Phase | Task | Status |
|-------|------|--------|
| 5.1 | TvClientActivity (Leanback) | ✅ DONE |
| 5.2 | TV Daisy Overlay (remote OK) | ✅ DONE |
| 5.3 | TV Input Handler (remote DPAD/OK/BACK) | ✅ DONE |
| 5.4 | mDNS Discovery (`_igruxa2._tcp.local.`) | ⏳ IN PROGRESS |
| 5.5 | QR Pairing Screen (Phone) | ✅ DONE (ARMSX2 has it) |
| 5.6 | WebRTC Transport (Phone→TV) | ⏳ IN PROGRESS |
| 6.1 | Phone Side: "TV Streaming" in Remote Play menu | ⏳ TODO |
| 6.2 | Phone Side: QR generation entry point | ⏳ TODO |
| 6.3 | SecondScreen/HDMI via ARMSX2 | ✅ EXISTS in ARMSX2 |
| 6.4 | Daisy Menu (OK) during stream | ✅ DONE |
| 6.5 | TV Streaming entry in settings/menu | ⏳ TODO |

## 4.5 File Tree Target (igruxa2/)

```
igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/
├── bios/
│   ├── BiosManager.kt
│   └── BiosManagerScreen.kt
├── catalog/
│   ├── GameCatalogClient.kt
│   └── GameCatalogScreen.kt
├── input/
│   ├── Port1Priority.kt
│   ├── PadRouter.kt
│   └── PadTab.kt
├── remoteplay/
│   ├── PairingScreen.kt
│   ├── QRCodeGenerator.kt
│   ├── TvProtocol.kt
│   └── RemotePlayHost.kt
├── ui/
│   ├── DaisyQuickMenuOverlay.kt
│   └── tv/
│       ├── TvClientActivity.kt
│       ├── TvDaisyOverlay.kt
│       └── TvInputHandler.kt
├── runtime/
├── config/
├── data/
├── input/ (ARMSX2 original)
├── navigation/
├── ... (all ARMSX2 packages renamed)
```

---

# 5. MIGRATION EXECUTION GUIDE (6 Phases)

> **Execute sequentially. Each phase = separate commit. Verify with `./gradlew assembleGithubDebug` before next phase.**

## PHASE 1: Restore igruxa2/ from igruxa2_restore/

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

# Remove broken igruxa2 app
rm -rf igruxa2/platforms/android/app

# Copy FULL ARMSX2 Android project
cp -r igruxa2_restore/platforms/android/app igruxa2/platforms/android/

# Copy root gradle files
cp igruxa2_restore/platforms/android/build.gradle.kts igruxa2/platforms/android/
cp igruxa2_restore/platforms/android/gradle.properties igruxa2/platforms/android/
cp igruxa2_restore/platforms/android/settings.gradle.kts igruxa2/platforms/android/
cp -r igruxa2_restore/platforms/android/gradle igruxa2/platforms/android/

# Verify
ls -la igruxa2/platforms/android/
# Should show: app/  build.gradle.kts  gradle.properties  settings.gradle.kts  gradle/
```

## PHASE 2: Rename Package com.armsx2 → com.garickbox.igruxa2

### 2.1 Move Sources

```bash
mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2
mv igruxa2/platforms/android/app/src/main/java/com/armsx2/* \
   igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/
rm -rf igruxa2/platforms/android/app/src/main/java/com/armsx2
```

### 2.2 Mass Replace in All .kt Files

```bash
cd igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2

find . -name "*.kt" -type f | while read f; do
  sed -i 's/package com\.armsx2/package com.garickbox.igruxa2/g' "$f"
  sed -i 's/import com\.armsx2\./import com.garickbox.igruxa2./g' "$f"
done

# Verify no remnants
grep -r "com.armsx2" . --include="*.kt" | head -5
# Should be empty (or only comments/strings)
```

### 2.3 Update build.gradle.kts (app module)

**File:** `igruxa2/platforms/android/app/build.gradle.kts`

```kotlin
// FIND and REPLACE:
namespace = "com.armsx2"
// TO:
namespace = "com.garickbox.igruxa2"

// applicationId uses gradle.properties (armsx2ApplicationId) - update there
```

### 2.4 Update gradle.properties (root android)

**File:** `igruxa2/platforms/android/gradle.properties`

```properties
# ADD/REPLACE:
armsx2.applicationId=com.garickbox.igruxa2
armsx2.channel=stable
armsx2.versionCode=194
armsx2.versionName=2.0.0
# Keep all other NDK/SDK/Compose versions as-is
```

### 2.5 AndroidManifest.xml

**File:** `igruxa2/platforms/android/app/src/main/AndroidManifest.xml`

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.garickbox.igruxa2">
    <!-- namespace in build.gradle.kts overrides, but fix for cleanliness -->
```

### 2.6 CMakeLists.txt - Check JNIEXPORT Names

```bash
grep -r "com_armsx2" igruxa2/platforms/android/app/src/main/cpp/ || echo "OK: no old package refs"
# JNIEXPORT should be Java_com_garickbox_igruxa2_*
```

### 2.7 Check Resources for Old Package

```bash
grep -r "com.armsx2" igruxa2/platforms/android/app/src/main/res/ || echo "OK"
grep -r "com.armsx2" igruxa2/platforms/android/app/src/main/AndroidManifest.xml || echo "OK"
```

---

## PHASE 3: Port 4 Killer Features from IGRUXA 1.x (app/)

**Source:** `app/src/main/java/com/garickbox/igruxa/`  
**Destination:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/`

### 3.1 Port 1 Priority — Verify/Complete

**Check:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/input/Port1Priority.kt`

```kotlin
package com.garickbox.igruxa2.input

// Should have 4 modes:
// AUTO, FORCE_PHYSICAL, FORCE_VIRTUAL, DISABLE_VIRTUAL
enum class Port1Mode { AUTO, FORCE_PHYSICAL, FORCE_VIRTUAL, DISABLE_VIRTUAL }
```

**Create if missing:** `PadRouter.kt`, `PadTab.kt` (adapt from `app/src/main/java/com/garickbox/igruxa/gamepad/`)

### 3.2 PS1 BIOS Manager — Create bios/ Package

```bash
mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/bios
mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/bios
```

**Copy & Adapt:**
- `app/src/main/java/com/garickbox/igruxa/core/BiosManager.kt` → `bios/BiosManager.kt`
- Create `bios/BiosManagerScreen.kt` (Compose UI)

**Key Methods:**
```kotlin
class BiosManager {
    fun detectBios(): Map<Region, BiosInfo>      // Auto-detect by MD5
    fun importBios(uri: Uri): Result<BiosInfo>   // Import from file
    fun downloadBios(region: Region): Result<BiosInfo>  // Download HLE BIOS
    fun getBiosPath(region: Region): String?     // Path for core
}
```

**Regions:** `NTSC_U`, `NTSC_J`, `PAL` (SCPH-1001, SCPH-5501, SCPH-7001, etc.)

### 3.3 Daisy Quick Menu — Compose Version

**Source:** `app/src/main/java/com/garickbox/igruxa/ui/DaisyQuickMenuOverlay.kt` (View)  
**Destination:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/DaisyQuickMenuOverlay.kt`

```kotlin
package com.garickbox.igruxa2.ui

import androidx.compose.runtime.Composable
import androidx.compose.material3.*
import androidx.compose.animation.*

@Composable
fun DaisyQuickMenuOverlay(
    isVisible: Boolean,
    onDismiss: () -> Unit,
    onFilterChange: (FilterType) -> Unit,
    onAspectChange: (AspectRatio) -> Unit
) {
    // Animated "Romashka" with 4 petals:
    // ▲ / ▼ — Filter (None, CRT, xBR, HQ4x, FSR)
    // ◀ / ▶ — Aspect (Auto, 4:3, 3:4, 16:9, Stretch, Fill)
    // OK/Enter — Toggle visibility
    // Back — Dismiss
}
```

**Hotkey Registration** (in EmulationActivity / GameInputHandler):
```kotlin
// KeyEvent.KEYCODE_DPAD_CENTER / KEYCODE_ENTER → DAISY_MENU
```

### 3.4 GameCatalogClient + games.json

```bash
mkdir -p igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/catalog
mkdir -p igruxa2/platforms/android/app/src/main/assets/catalog

cp app/src/main/java/com/garickbox/igruxa/catalog/GameCatalogClient.kt \
   igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/catalog/

cp app/src/main/assets/catalog/games.json \
   igruxa2/platforms/android/app/src/main/assets/catalog/

# Fix imports
sed -i 's/com.garickbox.igruxa/com.garickbox.igruxa2/g' \
   igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/catalog/GameCatalogClient.kt
```

**games.json** contains 284 games:
- 69 NES/Dendy
- 106 Sega MD/MS/GG/SG (includes Hollow Knight 16-Bit)
- 28 PS1 RUS
- GameROMs.ru live parser + custom URL download

### 3.5 Integrate into Navigation/Menu

1. Add "BIOS Manager" tab in PS1 settings
2. Add "Game Catalog" in main navigation
3. Connect Daisy Overlay in EmulationActivity (Phone) + TvClientActivity (TV)
4. Wire Port 1 settings in "Controller" settings screen

---

## PHASE 4: TV Streaming (Phone → TV WebRTC)

### 4.1 Phone Side — Extend RemotePlayHost

**Files in:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/remoteplay/`

| File | Purpose |
|------|---------|
| `RemotePlayHost.kt` | **EXTEND** for TV streaming (add TV mode) |
| `TvProtocol.kt` | TV signaling (offer/answer, ICE) — **USE** |
| `PairingScreen.kt` | QR code on phone — **USE** |
| `QRCodeGenerator.kt` | QR generation — **USE** |

**RemotePlayHost.kt additions:**
```kotlin
// Add TV streaming mode
enum class StreamMode { REMOTE_PLAY, TV_STREAMING }

fun startTvStreaming(
    surface: Surface,           // From PCSX2/Libretro frame provider
    audioTrack: AudioTrack,     // Opus/PCM output
    onStats: (StreamStats) -> Unit
) { ... }
```

### 4.2 TV Side — Leanback Client

**Files in:** `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/tv/`

| File | Purpose |
|------|---------|
| `TvClientActivity.kt` | Main TV screen (Leanback, BrowseSupportFragment) |
| `TvDaisyOverlay.kt` | Romashka on TV remote OK |
| `TvInputHandler.kt` | Remote DPAD/OK/BACK handling |

**TvClientActivity.kt skeleton:**
```kotlin
package com.garickbox.igruxa2.ui.tv

import android.os.Bundle
import androidx.leanback.app.GuidedStepSupportFragment
import androidx.leanback.widget.*

class TvClientActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tv_client_activity)
        // BrowseSupportFragment with header "IGRUXA 2.0 — Waiting for Phone..."
        // SurfaceView for H.264 video
        // AudioTrack for Opus/PCM
        // TvDaisyOverlay for remote OK
    }
}
```

**layout/tv_client_activity.xml:**
```xml
<androidx.leanback.widget.BrowseFrameLayout
    xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/browse_frame"
    android:layout_width="match_parent"
    android:layout_height="match_parent">
    <SurfaceView android:id="@+id/video_surface"
        android:layout_width="match_parent"
        android:layout_height="match_parent"/>
</androidx.leanback.widget.BrowseFrameLayout>
```

### 4.3 Discovery & Pairing Flow

| Component | Implementation |
|-----------|----------------|
| **mDNS (NSD)** | `NsdManager` → service `_igruxa2._tcp.local.` |
| **QR Code** | `PairingScreen` on phone → scanned by TV camera (or manual entry) |
| **WebRTC** | `libs.streamWebrtc` (in deps) → `PeerConnection` + DataChannel |

**Phone → TV Flow:**
1. Phone: `NsdManager.registerService()` → announce `_igruxa2._tcp.local.`
2. TV: `NsdManager.discoverServices()` → finds phone
3. Phone: shows QR with connection string (IP, port, token)
4. TV: scans QR → WebRTC offer
5. Phone: WebRTC answer → ICE → stream starts

### 4.4 AndroidManifest.xml — TV Activity

```xml
<!-- TV Client Activity (Leanback) -->
<activity
    android:name=".ui.tv.TvClientActivity"
    android:exported="true"
    android:banner="@drawable/tv_banner"
    android:label="@string/app_name"
    android:theme="@style/Theme.Leanback">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
    </intent-filter>
</activity>

<!-- Phone Main Activity -->
<activity
    android:name=".MainActivity"
    android:exported="true"
    android:label="@string/app_name">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
    </intent-filter>
</activity>
```

**tv_banner.xml** — copy from `app/src/main/res/drawable/tv_banner.xml` (320x180 dp).

---

## PHASE 5: Local Build & Verify

### 5.1 Environment Check

```bash
cd igruxa2/platforms/android
./gradlew --version
# Requires: JDK 21, Android SDK, NDK 29.0.14206865
```

### 5.2 Build Debug APK (Phone Server)

```bash
cd igruxa2/platforms/android
./gradlew assembleGithubDebug
# Output: app/build/outputs/apk/github/debug/app-github-debug.apk
```

### 5.3 Build TV APK (Separate Module/Flavor)

```bash
# Option A: Separate :tv module (recommended, <30 MB)
# Option B: Flavor "tv" in same module
# TODO: Implement after Phone APK works
```

### 5.4 Install on Phone

```bash
adb install -r igruxa2/platforms/android/app/build/outputs/apk/github/debug/app-github-debug.apk
```

### 5.5 Verification Checklist (ALL MUST PASS)

- [ ] App launches, no crashes on start
- [ ] **Port 1 Priority** works (4 modes: Auto, Force Physical, Force Virtual, Disable Virtual)
- [ ] **PS1 BIOS Manager** opens, import/download/MD5 verify work
- [ ] **Daisy Menu** (OK/Enter) opens Romashka, filter/aspect change live
- [ ] **GameCatalogClient** loads 284 games, search/filter work
- [ ] **TV Streaming:** Phone discovers TV via mDNS, QR scans, video 60fps
- [ ] **TV Daisy Menu** (TV remote OK) opens Romashka on TV
- [ ] **Gamepad on Phone** controls game on TV (Port 1 Lock works)
- [ ] Audio synchronized, no drift

---

## PHASE 6: Push to GitHub (TWO REPOSITORIES)

### 6.1 Submodule igruxa2 → Garickbox/ARMSX2 (fork)

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429/igruxa2

git init
git remote add origin https://github.com/Garickbox/ARMSX2.git

git add -A
git commit -m "feat(igruxa2): IGRUXA 2.0 base — ARMSX2 fork + package rename to com.garickbox.igruxa2 + 4 ports (Port1, BIOS, Daisy, Catalog) + TV Streaming (Phone→TV WebRTC)"

git push -u origin main
```

### 6.2 Update Submodule Pointer in Main Repo

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

# igruxa2 currently NOT a submodule (no .gitmodules), add it:
git submodule add https://github.com/Garickbox/ARMSX2.git igruxa2

# OR if exists as gitlink (160000 commit d2bf556):
git rm --cached igruxa2
git submodule add https://github.com/Garickbox/ARMSX2.git igruxa2

git add igruxa2 .gitmodules
git commit -m "chore(submodule): add igruxa2 submodule pointing to Garickbox/ARMSX2 (IGRUXA 2.0 fork)"
```

### 6.3 Push Main Repo Garickbox/IGRUXA

```bash
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

git add -A
git commit -m "feat: IGRUXA 2.0 — ARMSX2 fork + Port1/BIOS/Daisy/Catalog ports + TV Streaming (Phone→TV WebRTC, Leanback TV client)

- Port 1 Priority: 4 modes, physical gamepad never displaced
- PS1 BIOS Manager: HLE, MD5 verify, import, download
- Daisy Quick Menu: OK=Romashka (filter/aspect live), Compose
- GameCatalogClient: 284 games, GitHub + GameROMs.ru parser
- TV Streaming: WebRTC H.264/Opus, mDNS discovery, QR pairing
- TV Client: Leanback, Daisy overlay on TV remote, no gamepad on TV
- Package renamed: com.armsx2 → com.garickbox.igruxa2
- versionCode 194 (>= installed 193)"

git push origin main
```

### 6.4 GitHub Actions — Auto Build

**File:** `.github/workflows/build.yml` (already exists)

Must build:
1. **igruxa2 APK (Phone Server)** — `arm64-v8a` + `armeabi-v7a`
2. **TV Client APK (Leanback)** — `arm64-v8a`
3. **Sign with debug.keystore** (DO NOT CHANGE!)
4. **versionCode = GITHUB_RUN_NUMBER** (≥194)
5. **Upload artifacts / Create Release**

---

# 6. CRITICAL CONSTRAINTS & RULES (NEVER VIOLATE)

| Constraint | Reason |
|------------|--------|
| **debug.keystore NEVER CHANGE** | APK won't install over existing (versionCode 193) |
| **versionCode NEVER DECREASE** | Installed 193, new must be ≥194 (GITHUB_RUN_NUMBER) |
| **Termux Layer NEVER BREAK** | TermuxBridge/ChatTermuxRunner must work |
| **Pre-push: `git diff --check && git diff --stat`** | No trailing whitespace, verify change stats |
| **Package name: com.garickbox.igruxa2** | Fixed, matches GitHub repo |
| **minSdk 26, targetSdk 36** | From ARMSX2 |
| **NDK 29.0.14206865** | Pinned in build.gradle.kts |
| **Libretro cores: bundled** | fceumm, genesis_plus_gx, pcsx_rearmed, etc. |
| **PCSX2: native libpcsx2.so** | Downloaded at runtime from GitHub releases |
| **TV has NO gamepad** | All input on Phone only |

---

# 7. FILE PATHS & QUICK REFERENCE

## 7.1 Workspace Root

```
/data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429/
```

## 7.2 Key Files

| File | Path |
|------|------|
| **README** | `README.md` |
| **Tech Spec (TV Streaming)** | `IGRUXA_2.0_FORK_ARMSX2_TV_STREAMING.md` |
| **Integration Plan** | `IGRUXA2_INTEGRATION_PLAN.md` |
| **ARMSX2 Research** | `ARMSX2_RESEARCH.md` |
| **This Master KB** | `IGRUXA_2.0_MASTER_KNOWLEDGE_BASE.md` |
| **Build Workflow** | `.github/workflows/build.yml` |
| **igruxa2 app build.gradle.kts** | `igruxa2/platforms/android/app/build.gradle.kts` |
| **igruxa2 gradle.properties** | `igruxa2/platforms/android/gradle.properties` |
| **AndroidManifest.xml** | `igruxa2/platforms/android/app/src/main/AndroidManifest.xml` |
| **Port1Priority.kt** | `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/input/Port1Priority.kt` |
| **BiosManager.kt (to create)** | `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/bios/BiosManager.kt` |
| **DaisyQuickMenuOverlay.kt (to create)** | `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/DaisyQuickMenuOverlay.kt` |
| **GameCatalogClient.kt (to copy)** | `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/catalog/GameCatalogClient.kt` |
| **TvClientActivity.kt** | `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/ui/tv/TvClientActivity.kt` |
| **RemotePlayHost.kt** | `igruxa2/platforms/android/app/src/main/java/com/garickbox/igruxa2/remoteplay/RemotePlayHost.kt` |
| **games.json** | `igruxa2/platforms/android/app/src/main/assets/catalog/games.json` |
| **igruxa_upscale.cpp** | `igruxa2/platforms/android/app/src/main/cpp/igruxa_upscale.cpp` |

## 7.3 Source Files to Port (from app/)

| Feature | Source Path |
|---------|-------------|
| Port 1 Priority | `app/src/main/java/com/garickbox/igruxa/core/HardwareControllerConfig.kt` |
| PS1 BIOS Manager | `app/src/main/java/com/garickbox/igruxa/core/BiosManager.kt` |
| Daisy Quick Menu (View) | `app/src/main/java/com/garickbox/igruxa/ui/DaisyQuickMenuOverlay.kt` |
| GameCatalogClient | `app/src/main/java/com/garickbox/igruxa/catalog/GameCatalogClient.kt` |
| games.json | `app/src/main/assets/catalog/games.json` |
| tv_banner.xml | `app/src/main/res/drawable/tv_banner.xml` |

## 7.4 Useful Commands

```bash
# Main repo
cd /data/user/0/com.aether.app/files/github-projects/IGRUXA-a8d63429

# Submodule (igruxa2)
cd igruxa2/platforms/android/app

# Git status
git status

# Commit in submodule
git add -A && git commit -m "feat: ..."

# Update submodule ref in main
cd ../.. && git add igruxa2 && git commit -m "chore(submodule): update igruxa2"

# Push both
git push origin main

# Local build
cd igruxa2/platforms/android && ./gradlew assembleGithubDebug

# Install on phone
adb install -r app/build/outputs/apk/github/debug/app-github-debug.apk

# Logs
adb logcat -s "IGRUXA*" "TvClient*" "RemotePlay*" "WebRTC*" "PCSX2*"
```

---

# 8. FUTURE EXTENSIONS (Post-Launch)

| Feature | Description |
|---------|-------------|
| **Multi-TV** | Stream to multiple TVs simultaneously (split-screen co-op) |
| **Cloud Save Sync** | Google Drive / Self-hosted sync for saves, states, settings |
| **Netplay** | P2P UDP netplay via libretro `retro_netplay` + custom signaling |
| **Remote Play (Browser)** | Phone as server → Any device with browser (WebRTC) |
| **AI Upscaling** | Local ESRGAN / RealESRGAN for texture upscale |
| **Voice Chat** | Opus audio back-channel for co-op |
| **Tournament Mode** | Deterministic replay, frame-perfect input recording |
| **Accessibility** | Screen reader, high contrast, one-handed layouts |

---

## 🎯 FOR ANOTHER AI: HOW TO USE THIS FILE

1. **Read completely** — This IS the spec. No other files needed.
2. **Execute Phases 1-6 sequentially** — Each phase = commit + gradle build verification.
3. **Never skip verification** — `./gradlew assembleGithubDebug` must pass before next phase.
4. **Respect all constraints** — debug.keystore, versionCode, Termux, package name.
5. **Push to TWO repos** — Submodule → `Garickbox/ARMSX2`, Main → `Garickbox/IGRUXA`.
6. **When done** — GitHub Actions builds both APKs, creates Release.

**This file contains 100% of knowledge needed to build IGRUXA 2.0 from zero.**

---

## 9. LIVE BUILD PROGRESS (AUTO-UPDATED)

> **Последнее обновление:** 2026-12-18 11:53 UTC · **Единый репозиторий:** `Garickbox/IGRUXA` (`main`) · **Единый APK:** `:app:assembleGithubRelease` (`com.garickbox.igruxa2`)

### Выполнено в текущей интеграции
- [x] **База ARMSX2 в `igruxa2/`** (обычная папка без битого submodule, пакет `com.garickbox.igruxa2` + C++ JNI `Java_com_garickbox_igruxa2_*`).
- [x] **Очистка `base_extracted/`**: удалён мусор Ads/Play Services `.dex`; сохранены `libretro-db.sqlite` и `ppsspp.zip` в `app/src/main/assets/`.
- [x] **Системные ассоциации файлов (`ACTION_VIEW`)**: `.nes`, `.fds`, `.md`, `.gen`, `.smd`, `.sfc`, `.smc`, `.gba`, `.gb`, `.gbc`, `.n64`, `.z64`, `.v64`, `.nds`, `.cue`, `.pbp`, `.m3u`, `.iso`, `.bin`, `.chd`, `.cso`, `.zso`, `.gz`, `.elf`, `.zip` распределяются в `RetroEmulationActivity` или нативный PCSX2 (`MainActivityRuntime`).
- [x] **PS1 BIOS и движки**: `pcsx_rearmed` работает сразу «из коробки» через встроенный HLE BIOS; опциональный менеджер PS1 BIOS (`Ps1BiosManager` / `Ps1BiosSection`) встроен прямо в единый `BiosManagerScreen` рядом с PS2 BIOS.
- [x] **Port1Priority (4 режима) + PadRouter + PadTab**: выбор приоритета Порта 1 встроен в настройки контроллера ARMSX2.
- [x] **Меню «Ромашка» (`DaisyMenuController` + `DaisyQuickMenuOverlay`) + `SysHotkey`**: радиальное быстрое меню интегрировано в `EmulationMenuScreen` и `WindowImpl`.
- [x] **Каталог игр (284 игры) + модульный `RetroRomRepository` + `RetroEmulationActivity`**: встроен в `NavigationDrawer` и `AppNavigation`.
- [x] **Единый APK Phone + TV (`TvClientActivity` + `TvStreamSession` + QR-код)**: телефон транслирует видео/Opus по WebRTC без геймпада на ТВ; `TvClientActivity` запускается с Leanback Launcher.
- [x] **GitHub Actions (`.github/workflows/build.yml`)**: автозагрузка `arm64-v8a` `.so` ядер Libretro + сборка единого `IGRUXA-2.0.apk`.

### Следующие опциональные шаги (если понадобятся позже)
- [ ] Подключить дополнительные `.so` ядра в `build.yml` (`snes9x`, `mgba`, `mupen64plus_next`, `melonds`, `ppsspp`, `fbneo`) — распознавание расширений в `ConsoleSystem.kt` и `AndroidManifest.xml` уже готово.
- [ ] Расширить офлайн-поиск по `libretro-db.sqlite` в `GameCatalogScreen`.


---

## Audit & Fix Changelog (TV Audio / Daisy / Latency)
- Проверено состояние `Garickbox/1111`:
  - `IGRUXA_2.0_MASTER_KNOWLEDGE_BASE.md` совпадал с копией в `IGRUXA` (устарел относительно `RetroTvStreamer`, `TvStreamQuality`, `PhoneStreamScreenOverlay`, `rgpack`).
  - `проект.md` — сырой разбор APK ARMSX2 (proto/deps/ru.json/GameIndex.yaml), не актуальная дорожная карта IGRUXA.
- Исправленные критические баги:
  1. **Звук на ТВ для PS1 и всех Libretro-консолей**: добавлены `RetroCaptureService` (`mediaProjection` foreground service для Android 14+) и `RetroAudioCapturer` (`AudioPlaybackCaptureConfiguration` по `Process.myUid()`, 48 kHz стерео PCM 16-bit → `CHANNEL_AUDIO`). `RetroTvStreamer` теперь создаёт `CHANNEL_AUDIO`, включает `restrictCodecs` (аппаратный H.264), `GatherWait` и корректно отслеживает отключение.
  2. **Кнопки на «ромашке» ТВ (`TvDaisyOverlay`)**: в `TvClientActivity` `KEYCODE_DPAD_CENTER` больше не перехватывается при открытом меню; добавлены `FocusRequester` и видимая рамка фокуса для пульта ТВ. Исправлено соотношение сторон 4:3/16:9 через `BoxWithConstraints`.
  3. **Задержки («пинг» нажатий)**:
     - В `Port1Priority` + `PadRouter` + `RetroPlayerRouter` добавлен кэш `isPhysicalPadCached(deviceId)`, убраны IPC-вызовы `InputDevice.getDevice()` на каждое нажатие/движение стика; исправлена работа `SWAP_PHYSICAL` и коллизия 2 геймпадов в `TOUCH_P1_PHYSICAL_P2`.
     - В `RetroTvStreamer.argbToI420Fast` побайтовая запись заменена на буферизованную запись строк (кратно меньше нагрузка CPU).
     - В `RemotePlayHost.applyQuality` исправлены утечка `RemotePlayFrames` и потеря `onCapturerStarted(true)` при смене разрешения; добавлен учёт `TvBufferMode`.
     - В `RetroDisplayController` убраны лишние `requestLayout()`.
  4. **Единые настройки ТВ в «На ТВ (QR)»**: дублирующие кнопки качества/режима экрана убраны из `DaisyQuickMenuOverlay`; все параметры (`360p–1080p`, `30/60 FPS`, `Мин. пинг / Плавнее`, режим экрана телефона `Игра / Геймпад / Чёрный`, статус звука, QR и копирование ссылки) собраны в `PairingScreen.kt` (PS2) и `RetroTvQrOverlay.kt` (PS1/Retro).
  5. **Прочее**: блокировка утечки нажатий геймпада под `TvPairingHostOverlay` в `MainActivityRuntime`, убран `!!` в `RgPackInstaller`.
