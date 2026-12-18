# IGRUXA 2.0 — Technical Specification: Fork ARMSX2 + TV Streaming

**Project Codename:** IGRUXA 2.0 "Unified Console Server"
**Base:** ARMSX2 v8.0.1 (com.m32bit.videogames) — Native PCSX2 + LibretroDroid multi-system
**Goal:** Single app (Phone = Server) → TV (Client) streaming 60 FPS H.264 + Audio + Gamepad back-channel
**UI Strategy:** Adopt ARMSX2's Jetpack Compose UI (Material3, animated backgrounds, themes) — discard old IGRUXA XML UI
**Controller Stack:** Port IGRUXA's superior controller pairing / Port 1 switching / BT/USB/HID / Touch profiles

---

## 1. ARCHITECTURE OVERVIEW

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
│  │ Local Render│  │ TV Stream   │  │ SecondScreen│                  │
│  │ (Phone UI)  │  │ Encoder     │  │ (Dashboard) │                  │
│  └─────────────┘  └──────┬──────┘  └─────────────┘                  │
│                          │                                           │
│                 ┌────────┴────────┐                                  │
│                 ▼                 ▼                                  │
│        ┌────────────────┐  ┌────────────────┐                       │
│        │ H.264 Encoder  │  │ IMA ADPCM      │                       │
│        │ (MediaCodec)   │  │ Audio Encoder  │                       │
│        └───────┬────────┘  └───────┬────────┘                       │
│                │                   │                                │
│                └────────┬───────────┘                                │
│                         ▼                                            │
│              ┌─────────────────────┐                                 │
│              │ UDP Transport       │  (RTP-like, low latency)       │
│              │ (ManagedSocketLoop) │                                 │
│              └──────────┬──────────┘                                 │
│                         │                                            │
└─────────────────────────┼────────────────────────────────────────────┘
                          │
          ┌───────────────┴───────────────┐
          ▼                               ▼
┌─────────────────────┐         ┌─────────────────────┐
│   TV CLIENT APP     │         │  CONTROLLER BACK-   │
│   (Android TV)      │         │  CHANNEL (UDP)      │
│  ┌───────────────┐  │         │  ┌───────────────┐  │
│  │ H.264 Decoder │  │◄────────┤  │ Button/Stick  │  │
│  │ (MediaCodec)  │  │         │  │ State Packets │  │
│  └───────────────┘  │         │  └───────────────┘  │
│  ┌───────────────┐  │         └─────────────────────┘
│  │ Audio Decoder │  │
│  │ (AudioTrack)  │  │
│  └───────────────┘  │
└─────────────────────┘
```

---

## 2. CORE COMPONENTS FROM ARMSX2 TO ADOPT

### 2.1 Native Cores (Pre-bundled in split_config.arm64_v8a.apk)

| System | Core | Library | Status |
|--------|------|---------|--------|
| **PS2** | **PCSX2 (Native)** | `libpcsx2.so` (runtime download) | ✅ Primary |
| **PS1** | pcsx_rearmed | `libpcsx_rearmed_libretro_android.so` | ✅ Bundled |
| **Sega MD/GG/SMS** | genesis_plus_gx | `libgenesis_plus_gx_libretro_android.so` | ✅ Bundled |
| **NES/FDS** | fceumm | `libfceumm_libretro_android.so` | ✅ Bundled |
| **SNES** | snes9x | `libsnes9x_libretro_android.so` | ✅ Bundled |
| **GBA** | mgba | `libmgba_libretro_android.so` | ✅ Bundled |
| **NDS** | desmume | `libdesmume_libretro_android.so` | ✅ Bundled |
| **PSP** | ppsspp | `libppsspp_libretro_android.so` | ✅ Bundled |
| **3DS** | citra | `libcitra_libretro_android.so` | ✅ Bundled |
| **N64** | mupen64plus_next | `libmupen64plus_next_gles3_libretro_android.so` | ✅ Bundled |
| **Arcade** | fbneo | `libfbneo_libretro_android.so` | ✅ Bundled |
| **MAME** | mame2003_plus | `libmame2003_plus_libretro_android.so` | ✅ Bundled |
| **Atari 2600/5200/7800** | stella/prosystem | `libstella_*`, `libprosystem_*` | ✅ Bundled |
| **Lynx** | handy | `libhandy_libretro_android.so` | ✅ Bundled |
| **WonderSwan** | mednafen_wswan | `libmednafen_wswan_libretro_android.so` | ✅ Bundled |
| **Neo Geo Pocket** | mednafen_ngp | `libmednafen_ngp_libretro_android.so` | ✅ Bundled |
| **PC Engine** | mednafen_pce_fast | `libmednafen_pce_fast_libretro_android.so` | ✅ Bundled |
| **GB/GBC** | gambatte | `libgambatte_libretro_android.so` | ✅ Bundled |
| **MelonDS** | melonds | `libmelonds_libretro_android.so` | ✅ Bundled |
| **DOSBox** | dosbox_pure | `libdosbox_pure_libretro_android.so` | ✅ Bundled |

**Total: 20+ systems, 1 native + 19 libretro**

### 2.2 LibretroDroid Bridge (Already in ARMSX2)
- `liblibretrodroid.so` (1.9 MB) — Libretro core loader
- `libemucore.so` (31 MB) — Emulation core utilities
- `GLRetroView` — OpenGL/Vulkan rendering surface
- Core management: download, verify, load, unload

### 2.3 UI Framework (Jetpack Compose + Material3)
**Adopt entirely — discard old XML layouts:**

| Component | ARMSX2 Implementation | IGRUXA 2.0 Action |
|-----------|----------------------|-------------------|
| **Theme System** | `LibraryBackgroundColorPreferences`, animated waves, accent colors, dark/light | **Adopt** — extend with per-console themes |
| **Library Screen** | Grid/List, categories, recent shelf, search, cover art, animations | **Adopt** — add multi-console tabs |
| **Settings Hub** | Hierarchical categories, per-game overrides (Global/PerGame/ThisGame) | **Adopt** — merge EmuCore settings |
| **Gamepad Config** | TouchControls (profiles, opacity, size), PadRouter, UsbRumble, GunBlockers | **Adopt + Merge IGRUXA Port 1 logic** |
| **SecondScreen** | Presentation API dashboard (tiles: cover, stats, macros, RA) | **Extend → TV Stream View** |
| **Shaders** | Slang preset browser, ShaderChain, TV Shader, FSR/CAS/Anime4K | **Adopt** |
| **Achievements** | RetroAchievements integration (hardcore, leaderboards) | **Adopt** |
| **Texture Packs** | HD texture replacement (.slangp), auto-download | **Adopt** |
| **Online Icons** | Cover art from memcard/disc/online DB | **Adopt** |
| **BIOS Manager** | PS2 BIOS, PS1 BIOS, Arcade BIOS (Namco 246/256) | **Adopt + Unify** |

---

## 3. TV STREAMING SUBSYSTEM — NEW IMPLEMENTATION

### 3.1 Requirements
- **Latency:** < 50 ms glass-to-glass (phone → TV)
- **Framerate:** 60 FPS locked (NTSC) / 50 FPS (PAL)
- **Resolution:** Up to 1080p60 (TV limit), adaptive bitrate
- **Audio:** 48 kHz stereo, < 20 ms latency
- **Back-channel:** Button/Stick state @ 1000 Hz, < 10 ms latency
- **Discovery:** mDNS / SSDP / Broadcast, QR code pairing
- **Security:** DTLS 1.3 or AES-GCM + Curve25519 key exchange

### 3.2 Video Pipeline (Phone Side)

```
Game Core (Vulkan/OpenGL)
        │
        ▼
┌───────────────────┐
│ Frame Extractor   │  (GL_EXT_external_buffer / Vulkan external memory)
│ - Zero-copy       │
│ - RGBA → NV12     │
│ - Timestamp       │
└─────────┬─────────┘
          │
          ▼
┌───────────────────┐
│ H.264 Encoder     │  (MediaCodec CONFIGURE_FLAG_LOW_LATENCY)
│ - Profile: High   │
│ - Level: 4.1      │
│ - GOP: 1 (I-frame every frame) or 2
│ - Bitrate: 8-20 Mbps (adaptive)
│ - RC: CBR/VBR     │
│ - SPS/PPS in-band │
└─────────┬─────────┘
          │
          ▼
┌───────────────────┐
│ RTP Packetizer    │  (RFC 6184 - H.264 over RTP)
│ - NAL unit split  │
│ - FU-A fragmentation
│ - Timestamp sync  │
│ - Sequence nums   │
└─────────┬─────────┘
          │
          ▼
┌───────────────────┐
│ UDP Sender        │  (ManagedSocketLoop)
│ - Target IP:Port  │
│ - Socket buffer   │
│ - Pacing (token bucket)
│ - FEC (optional)  │
└───────────────────┘
```

**Key Classes to Implement:**
```kotlin
// Frame extraction from Vulkan/OpenGL
class FrameProvider(private val core: EmulationCore) {
    fun acquireFrame(): FrameData  // Zero-copy, returns NV12 + timestamp + fence
    fun releaseFrame(frame: FrameData)
}

data class FrameData(
    val yPlane: ByteBuffer,
    val uvPlane: ByteBuffer,
    val width: Int,
    val height: Int,
    val strideY: Int,
    val strideUV: Int,
    val presentationTimeUs: Long,
    val syncFence: SyncFence?  // For Vulkan semaphore
)

// Low-latency H.264 encoder
class LowLatencyH264Encoder(
    width: Int, height: Int, bitrateBps: Int, framerate: Int
) {
    fun configure()
    fun encodeFrame(frame: FrameData): List<ByteArray>  // Returns NAL units
    fun requestIDR()
    fun release()
}

// UDP Transport with pacing + FEC
class UdpStreamTransport(
    target: InetSocketAddress,
    mtu: Int = 1400,
    fecEnabled: Boolean = true
) {
    fun sendPacket(payload: ByteArray, timestampUs: Long, isKeyFrame: Boolean)
    fun setBitrate(bps: Long)
    fun getStats(): TransportStats
}
```

### 3.3 Audio Pipeline (Phone Side)

```
SPU2 / APU (Core Audio)
        │
        ▼
┌───────────────────┐
│ Resampler         │  (48 kHz → 48 kHz, stereo)
│ - Linear/SoXR     │
└─────────┬─────────┘
          │
          ▼
┌───────────────────┐
│ IMA ADPCM Encoder │  (4:1 compression, low latency)
│ - Block: 256 smpls│
│ - Predictor       │
└─────────┬─────────┘
          │
          ▼
┌───────────────────┐
│ RTP Packetizer    │  (RFC 3551 - Audio over RTP)
│ - Timestamp       │
│ - Sequence        │
└─────────┬─────────┘
          │
          ▼
    (Same UDP Transport)
```

**Audio Codec Choice:** IMA ADPCM (simple, 4:1, low CPU) or Opus (better quality, more CPU). **Start with IMA ADPCM** — matches IGRUXA legacy.

### 3.4 Controller Back-Channel (TV → Phone)

```
TV Client (Gamepad Input)
        │
        ▼
┌───────────────────┐
│ Input Sampler     │  (1000 Hz polling)
│ - Buttons         │
│ - Sticks (L/R)    │
│ - Triggers (L2/R2)│
│ - Gyro/Accel      │
└─────────┬─────────┘
          │
          ▼
┌───────────────────┐
│ Delta Encoder     │  (Only send changes + periodic full state)
│ - Bitpack buttons │
│ - 16-bit sticks   │
│ - Timestamp       │
└─────────┬─────────┘
          │
          ▼
┌───────────────────┐
│ UDP Sender        │  (Same socket, different port or multiplexed)
│ - Reliable-ish    │  (NACK for critical packets)
│ - < 5 ms interval │
└───────────────────┘
```

**Packet Format (Binary):**
```c
struct ControllerPacket {
    uint32_t sequence;        // Monotonic
    uint64_t timestamp_us;    // Phone clock (synced via NTP-like)
    uint32_t buttons;         // Bitmask (matches Ps1Buttons/PadButtons)
    int16_t  lx, ly;          // Left stick [-32768, 32767]
    int16_t  rx, ry;          // Right stick
    uint16_t lt, rt;          // Triggers [0, 65535]
    int16_t  gx, gy, gz;      // Gyro (optional)
    int16_t  ax, ay, az;      // Accel (optional)
    uint8_t  battery;         // 0-100
    uint8_t  connection_type; // 0=BT, 1=USB, 2=Touch, 3=Virtual
    uint16_t crc16;           // CRC16-CCITT
};
```

### 3.5 TV Client (Android TV App — Separate APK or Same APK with TV Launcher)

```
┌────────────────────────────────────────────────────────────┐
│                    TV RECEIVER ACTIVITY                     │
├────────────────────────────────────────────────────────────┤
│  SurfaceView (Secure)                                      │
│       │                                                     │
│       ▼                                                     │
│  ┌─────────────────┐    ┌─────────────────┐                │
│  │ H.264 Decoder   │    │ Audio Decoder   │                │
│  │ (MediaCodec)    │    │ (AudioTrack)    │                │
│  │ - Low latency   │    │ - Low latency   │                │
│  │ - Surface input │    │ - 48kHz stereo  │                │
│  └────────┬────────┘    └────────┬────────┘                │
│           │                      │                          │
│           ▼                      ▼                          │
│    [Render Loop]           [Audio Playback]                 │
│           │                                                              │
│           ▼                                                              │
│    ┌─────────────────┐                                                  │
│    │ Input Forwarder │  (Gamepad → UDP back-channel)                   │
│    │ - KeyEvent      │                                                  │
│    │ - MotionEvent   │                                                  │
│    │ - Generic Motion│                                                  │
│    └─────────────────┘                                                  │
└────────────────────────────────────────────────────────────┘
```

**TV Client Features:**
- **Auto-discovery** via mDNS (`_igruxa._udp.local.`) or broadcast
- **QR Code pairing** (phone shows QR, TV scans via camera or manual entry)
- **Latency display** (ping, encode, decode, render times)
- **Quality selector** (Bitrate: 5/10/15/20 Mbps, Resolution: 720p/1080p)
- **Controller mapping** (TV-side gamepad → virtual Port 1)
- **OSD** (FPS, bitrate, latency, battery)

---

## 4. CONTROLLER SUBSYSTEM — MERGE IGRUXA + ARMSX2

### 4.1 IGRUXA Superior Features to Preserve
| Feature | IGRUXA Implementation | ARMSX2 Equivalent | Action |
|---------|----------------------|-------------------|--------|
| **Port 1 Locking** | `HardwareControllerConfig.setPort1DeviceId()` — physical gamepad never displaced by virtual | `PadRouter` routes but no explicit Port 1 lock | **PORT IGRUXA LOGIC** |
| **BT/USB HID Pairing** | System-level pairing, persistent across reboots | `UsbPadTakeover` + `PadRouter` | **MERGE** |
| **DualShock 4/5 Touchpad** | Mouse emulation, swipe gestures | Not present | **PORT** |
| **Gyro Aiming** | Sixaxis/DualSense gyro → mouse/right stick | Not present | **PORT** |
| **Trigger Adapters** | Adaptive trigger resistance (DualSense) | Not present | **PORT** |
| **Multi-touch Gamepad** | `MultiTouchGamepadView` + `Ps1MultiTouchGamepadView` | `TouchControls` (more advanced) | **ADOPT ARMSX2 + ADD IGRUXA PROFILES** |
| **Controller Skins** | Basic | Full skin system (built-in + GitHub) | **ADOPT ARMSX2** |
| **Haptics** | 4 levels, per-emulator | Not present | **PORT IGRUXA** |

### 4.2 Unified Controller Architecture

```kotlin
// Unified interface for all input sources
interface ControllerSource {
    val deviceId: Int
    val name: String
    val type: ControllerType  // PHYSICAL_BT, PHYSICAL_USB, VIRTUAL_TOUCH, VIRTUAL_KEYBOARD, SECOND_SCREEN
    val capabilities: ControllerCapabilities
    
    fun pollState(): ControllerState
    fun setVibration(strong: Float, weak: Float)
    fun setLedColor(color: Int)
    fun setGyroEnabled(enabled: Boolean)
}

// Port Manager — SINGLE SOURCE OF TRUTH FOR PORT 1
class PortManager {
    // Port 1 = Primary physical controller (never virtual)
    var port1Source: ControllerSource? = null
        private set
    
    // Port 2-4 = Additional controllers
    val portSources = mutableMapOf<Int, ControllerSource>()
    
    fun claimPort1(source: ControllerSource): Boolean
    fun releasePort1(source: ControllerSource)
    fun assignPort(source: ControllerSource, preferredPort: Int): Int
    fun getPort(source: ControllerSource): Int?
    
    // Core-specific mapping
    fun getCoreMapping(core: ConsoleSystem): CoreControllerMapping
}

data class CoreControllerMapping(
    val portAssignments: Map<Int, ControllerSource>,  // Port -> Source
    val buttonMaps: Map<Int, ButtonMap>,             // Port -> ButtonMap
    val analogMode: AnalogMode,                      // DIGITAL / ANALOG / DUALSHOCK
    val rumbleEnabled: Boolean,
    val gyroEnabled: Boolean
)
```

### 4.3 Touch Control System (Adopt ARMSX2 `TouchControls`)

```kotlin
// ARMSX2 TouchControls — adopt entirely
class TouchControlProfile(
    val id: String,
    val name: String,
    val layout: TouchLayout,           // Buttons, sticks, triggers, macros
    val opacity: Float = 0.7f,
    val scale: Float = 1.0f,
    val hapticsLevel: Int = 2,
    val analogsVisible: Boolean = true,
    val macros: List<MacroDefinition>
) {
    fun toXml(): String  // For export/share
    companion object {
        fun fromXml(xml: String): TouchControlProfile
    }
}

// TouchLayout — Compose-based, fully customizable
@Composable
fun TouchOverlay(
    profile: TouchControlProfile,
    onInput: (TouchEvent) -> Unit,
    modifier: Modifier = Modifier
)
```

---

## 5. SETTINGS SYSTEM — UNIFY ARMSX2 SETTINGSSCOPE + IGRUXA CONSOLE-SPECIFIC

### 5.1 Settings Hierarchy (Adopt ARMSX2 `SettingsScope`)

```
Global Settings (Default for all consoles)
    │
    ├── Console-Specific Global (NES Global, Sega Global, PS1 Global, PS2 Global)
    │       │
    │       └── Per-Game Overrides (by Serial + CRC)
    │               │
    │               └── Runtime (ThisGame) — volatile, discarded on exit
    │
    └── TV Streaming Settings (Global)
            │
            └── Per-TV Profile (Living Room TV, Bedroom TV, Projector)
```

### 5.2 Settings Data Classes (Port from ARMSX2 `config/` package)

```kotlin
// Master settings container
data class AppSettings(
    val global: GlobalSettings,
    val console: Map<ConsoleSystem, ConsoleGlobalSettings>,
    val tvStreaming: TvStreamingSettings,
    val controller: ControllerSettings,
    val ui: UiSettings,
    val advanced: AdvancedSettings
)

// Per-console global (extends ARMSX2 EmuCoreSettings + GraphicsSettings + ...)
data class ConsoleGlobalSettings(
    val emuCore: EmuCoreSettings,      // All EmuCore/* keys
    val graphics: GraphicsSettings,    // Renderer, Resolution, Upscaling, Shaders
    val display: DisplaySettings,      // Aspect, Crop, Orientation
    val cpu: CpuSettings,              // Recompiler, Rounding
    val frameLimit: FrameLimitSettings,// VSync, FrameLimit, NTSC/PAL
    val hwFixes: HwFixesSettings,      // User Hacks
    val audio: AudioSettings,          // SPU2, Latency
    val system: SystemSettings,        // FastBoot, BIOS, Memcards
    val network: NetworkSettings,      // Dev9, Netplay
    val osd: OsdSettings,              // OSD elements
    val output: OutputSettings,        // Video out, Recording
    val achievements: AchievementsSettings,
    val autoTune: AutoTuneSettings
)

// TV Streaming settings
data class TvStreamingSettings(
    val enabled: Boolean = true,
    val discoveryMethod: DiscoveryMethod = DiscoveryMethod.MDNS,
    val video: VideoStreamConfig = VideoStreamConfig(),
    val audio: AudioStreamConfig = AudioStreamConfig(),
    val control: ControlChannelConfig = ControlChannelConfig(),
    val tvProfiles: Map<String, TvProfile> = emptyMap(),
    val autoStartOnTvDetected: Boolean = false
)

data class VideoStreamConfig(
    val codec: VideoCodec = VideoCodec.H264_HIGH,
    val maxBitrateMbps: Int = 15,
    val minBitrateMbps: Int = 5,
    val targetFramerate: Int = 60,
    val maxResolution: Resolution = Resolution.FHD_1080P,
    val keyframeInterval: Int = 1,      // 1 = every frame (lowest latency)
    val enableFec: Boolean = true,
    val fecOverheadPercent: Int = 10,
    val pacingMode: PacingMode = PacingMode.TOKEN_BUCKET,
    val hardwareEncoder: Boolean = true,
    val encoderPreset: EncoderPreset = EncoderPreset.LOW_LATENCY
)

data class AudioStreamConfig(
    val codec: AudioCodec = AudioCodec.IMA_ADPCM,
    val sampleRate: Int = 48000,
    val channels: Int = 2,
    val bitrateKbps: Int = 192,  // For Opus; ignored for ADPCM
    val blockSize: Int = 256,    // ADPCM block
    val enableJitterBuffer: Boolean = true,
    val jitterBufferMs: Int = 20
)

data class ControlChannelConfig(
    val pollingRateHz: Int = 1000,
    val sendIntervalMs: Int = 4,      // 250 Hz base, delta compressed
    val requireAck: Boolean = false,  // UDP, best effort
    val encryption: EncryptionMode = EncryptionMode.AES_GCM_256
)
```

---

## 6. UI ARCHITECTURE — JETPACK COMPOSE (ADOPT ARMSX2)

### 6.1 Navigation Graph (Single Activity, Compose Navigation)

```kotlin
@Composable
fun AppNavHost(
    modifier: Modifier = Modifier,
    startDestination: String = Screen.Library.route
) {
    val navController = rememberNavController()
    NavHost(navController, startDestination, modifier) {
        // Main Library (console selector + game grid)
        composable(Screen.Library.route) {
            LibraryScreen(onConsoleSelected = { console ->
                navController.navigate(Screen.ConsoleLibrary(console).route)
            })
        }
        
        // Per-console library
        composable(
            route = Screen.ConsoleLibrary.routePattern,
            arguments = listOf(navArgument("console") { type = ConsoleSystemNavigatorType })
        ) { backStackEntry ->
            val console = backStackEntry.getConsole()
            ConsoleLibraryScreen(
                console = console,
                onGameSelected = { game ->
                    navController.navigate(Screen.Emulation(console, game).route)
                },
                onSettingsClick = { navController.navigate(Screen.ConsoleSettings(console).route) }
            )
        }
        
        // Emulation (game running)
        composable(
            route = Screen.Emulation.routePattern,
            arguments = listOf(
                navArgument("console") { type = ConsoleSystemNavigatorType },
                navArgument("gameId") { type = StringType }
            )
        ) { backStackEntry ->
            val console = backStackEntry.getConsole()
            val gameId = backStackEntry.getString("gameId")!!
            EmulationScreen(
                console = console,
                gameId = gameId,
                onPauseMenu = { navController.navigate(Screen.PauseMenu(console, gameId).route) },
                onTvStreamToggle = { enabled -> tvStreamingViewModel.toggleStreaming(enabled) }
            )
        }
        
        // Pause Menu (Daisy/Romashka)
        composable(
            route = Screen.PauseMenu.routePattern,
            arguments = listOf(
                navArgument("console") { type = ConsoleSystemNavigatorType },
                navArgument("gameId") { type = StringType }
            )
        ) { backStackEntry ->
            PauseMenuScreen(
                console = backStackEntry.getConsole(),
                gameId = backStackEntry.getString("gameId")!!,
                onResume = { navController.popBackStack() },
                onSaveState = { slot -> emulationViewModel.saveState(slot) },
                onLoadState = { slot -> emulationViewModel.loadState(slot) },
                onChangeDisc = { discNum -> emulationViewModel.changeDisc(discNum) },
                onControllerConfig = { navController.navigate(Screen.ControllerConfig(console).route) },
                onVideoSettings = { navController.navigate(Screen.VideoSettings(console).route) },
                onExit = { navController.popBackStackTo(Screen.Library.route) }
            )
        }
        
        // Settings Hub (hierarchical)
        composable(
            route = Screen.Settings.routePattern,
            arguments = listOf(navArgument("scope") { type = SettingsScopeNavigatorType })
        ) { backStackEntry ->
            val scope = backStackEntry.getSettingsScope()
            SettingsHubScreen(scope = scope)
        }
        
        // TV Streaming
        composable(Screen.TvStreaming.route) {
            TvStreamingScreen(
                onPairNewTv = { navController.navigate(Screen.TvPairing.route) },
                onTvSelected = { tv -> tvStreamingViewModel.connectToTv(tv) }
            )
        }
        
        // TV Pairing (QR Code / Manual)
        composable(Screen.TvPairing.route) {
            TvPairingScreen(onPaired = { tv -> navController.popBackStack() })
        }
        
        // Second Screen Dashboard (phone as controller display)
        composable(Screen.SecondScreen.route) {
            SecondScreenDashboard()
        }
    }
}
```

### 6.2 Screen Components (Adopt + Extend ARMSX2)

| Screen | ARMSX2 Base | IGRUXA 2.0 Extensions |
|--------|-------------|----------------------|
| `LibraryScreen` | Animated background, categories, recent shelf, search | **Add console tabs** (8-bit / 16-bit / PS1 / PS2 / Arcade) |
| `ConsoleLibraryScreen` | Game grid, cover art, filters, sort | **Merge** — use ARMSX2 grid + IGRUXA catalog (203 games + GameROMs.ru) |
| `EmulationScreen` | `GLRetroView` + touch overlay + OSD | **Add TV Stream button**, Port 1 indicator, Daisy menu (OK button) |
| `PauseMenuScreen` | Not present (ARMSX2 uses Back key) | **Implement Daisy** (OK = filter/aspect, Back = full menu) |
| `SettingsHubScreen` | Hierarchical, per-game overrides | **Adopt fully** — add TV Streaming category |
| `ControllerConfigScreen` | `TouchControls`, `PadRouter`, skins | **Add Port 1 Lock**, Gyro, Trigger adapters, Haptics |
| `VideoSettingsScreen` | `GraphicsSettings` (Renderer, Upscale, Shaders) | **Adopt** — add TV Stream quality |
| `TvStreamingScreen` | `SecondScreen` (dashboard only) | **New** — Stream control, TV list, Quality, Latency stats |
| `TvPairingScreen` | None | **New** — QR scan, mDNS discovery, Manual IP |
| `SecondScreenDashboard` | `SecondScreen` (tiles: cover, stats, macros) | **Extend** — Add virtual gamepad, Macros, Stream preview |

---

## 7. BUILD SYSTEM & DEPENDENCIES

### 7.1 Gradle Configuration (Merge IGRUXA + ARMSX2)

```kotlin
// build.gradle.kts (Project)
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "1.9.25" apply false
    id("com.google.devtools.ksp") version "1.9.25-1.0.14" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "1.9.25" apply false
}

// app/build.gradle.kts
android {
    namespace = "com.garickbox.igruxa2"
    compileSdk = 34
    
    defaultConfig {
        applicationId = "com.garickbox.igruxa2"
        minSdk = 26  // ARMSX2 requires 26 for Vulkan
        targetSdk = 34
        versionCode = 200  // New series
        versionName = "2.0.0"
        
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
        
        externalNativeBuild {
            cmake {
                arguments(
                    "-DANDROID_STL=c++_shared",
                    "-DPCSX2_ANDROID=ON",
                    "-DCMAKE_CXX_FLAGS=-fexceptions -frtti"
                )
            }
        }
    }
    
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "proguard-armsx2.pro"  // ARMSX2 specific
            )
        }
    }
    
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
    
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-Xopt-in=kotlin.RequiresOptIn",
            "-Xopt-in=kotlinx.coroutines.ExperimentalCoroutinesApi"
        )
    }
}

dependencies {
    // Core
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.compose.ui:ui:1.6.7")
    implementation("androidx.compose.ui:ui-graphics:1.6.7")
    implementation("androidx.compose.ui:ui-tooling-preview:1.6.7")
    implementation("androidx.compose.material3:material3:1.2.1")
    implementation("androidx.compose.material3:material3-window-size-class:1.2.1")
    implementation("androidx.constraintlayout:constraintlayout-compose:1.1.0")
    
    // Coroutines + Flow
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    
    // Serialization (settings, game DB)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    
    // Room (Game DB, Settings)
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    
    // MediaCodec / MediaPlayer
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-decoder:1.4.1")
    
    // Networking (mDNS, UDP)
    implementation("com.jmdns:jmdns:3.5.7")
    implementation("io.ktor:ktor-client-android:2.3.8")
    implementation("io.ktor:ktor-client-content-negotiation:2.3.8")
    implementation("io.ktor:ktor-serialization-kotlinx-json:2.3.8")
    
    // Crypto (DTLS/AES-GCM)
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    
    // QR Code
    implementation("com.google.zxing:core:3.5.2")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    
    // LibretroDroid (from ARMSX2)
    implementation("com.github.Swordfish90:LibretroDroid:0.13.2")
    
    // PCSX2 Native (JNI Bridge)
    // Built from source via CMake
    
    // Testing
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.6.7")
}
```

### 7.2 CMake — PCSX2 Native Bridge

```cmake
# src/main/cpp/CMakeLists.txt
cmake_minimum_required(VERSION 3.22.1)
project(igruxa2_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_ANDROID_STL c++_shared)

# PCSX2 submodule (git submodule from ARMSX2/PCSX2 fork)
add_subdirectory(${CMAKE_SOURCE_DIR}/pcsx2)

# Our JNI Bridge
add_library(igruxa2_pcsx2_bridge SHARED
    pcsx2_bridge.cpp
    pcsx2_jni.cpp
    frame_provider.cpp
    h264_encoder.cpp
    udp_transport.cpp
    audio_codec.cpp
    controller_backchannel.cpp
)

target_link_libraries(igruxa2_pcsx2_bridge
    PRIVATE
        pcsx2::pcsx2
        ${log-lib}
        ${android-lib}
        ${mediandk-lib}
        ${vulkan-lib}
        EGL
        GLESv3
        mediandk
        sync
)

# Copy PCSX2 shared libs to jniLibs
add_custom_command(TARGET igruxa2_pcsx2_bridge POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
        $<TARGET_FILE:pcsx2::pcsx2>
        ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libpcsx2.so
)
```

### 7.3 PCSX2 JNI Bridge (Key Exports)

```cpp
// pcsx2_jni.cpp — JNI exports for Kotlin
#include <jni.h>
#include <pcsx2/pcsx2_api.h>

extern "C" {

// Core lifecycle
JNIEXPORT jlong JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeInit
    (JNIEnv* env, jobject thiz, jstring biosPath, jstring gamePath, jobject settings);

JNIEXPORT void JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeRun
    (JNIEnv* env, jobject thiz, jlong handle);

JNIEXPORT void JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativePause
    (JNIEnv* env, jobject thiz, jlong handle);

JNIEXPORT void JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeResume
    (JNIEnv* env, jobject thiz, jlong handle);

JNIEXPORT void JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeShutdown
    (JNIEnv* env, jobject thiz, jlong handle);

// Frame extraction for streaming
JNIEXPORT jobject JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeAcquireFrame
    (JNIEnv* env, jobject thiz, jlong handle);

JNIEXPORT void JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeReleaseFrame
    (JNIEnv* env, jobject thiz, jlong handle, jobject frame);

// Controller input injection
JNIEXPORT void JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeSetControllerState
    (JNIEnv* env, jobject thiz, jlong handle, jint port, jlong statePtr);

// Save/Load state
JNIEXPORT jbyteArray JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeSaveState
    (JNIEnv* env, jobject thiz, jlong handle, jint slot);

JNIEXPORT jboolean JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeLoadState
    (JNIEnv* env, jobject thiz, jlong handle, jint slot, jbyteArray data);

// Settings application
JNIEXPORT void JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeApplySettings
    (JNIEnv* env, jobject thiz, jlong handle, jobject settings);

// BIOS/Plugins
JNIEXPORT jboolean JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeLoadBios
    (JNIEnv* env, jobject thiz, jlong handle, jstring biosPath);

JNIEXPORT jobjectArray JNICALL Java_com_garickbox_igruxa2_core_Pcsx2NativeBridge_nativeListPlugins
    (JNIEnv* env, jobject thiz, jlong handle);

}
```

---

## 8. TV CLIENT APP (Separate Module)

### 8.1 Module Structure
```
igruxa2-tv-client/
├── src/
│   ├── main/
│   │   ├── AndroidManifest.xml  (android.software.leanback, tv launcher)
│   │   ├── java/com/garickbox/igruxa2/tv/
│   │   │   ├── TvReceiverActivity.kt
│   │   │   ├── TvMainActivity.kt      (Leanback launcher)
│   │   │   ├── decoder/
│   │   │   │   ├── H264Decoder.kt
│   │   │   │   ├── AudioDecoder.kt
│   │   │   │   └── SyncRenderer.kt
│   │   │   ├── network/
│   │   │   │   ├── UdpReceiver.kt
│   │   │   │   ├── DiscoveryClient.kt
│   │   │   │   └── PairingManager.kt
│   │   │   ├── input/
│   │   │   │   ├── GamepadForwarder.kt
│   │   │   │   └── KeyEventMapper.kt
│   │   │   └── ui/
│   │   │       ├── LatencyOverlay.kt
│   │   │       ├── QualitySelector.kt
│   │   │       └── PairingScreen.kt
│   │   └── res/
│   │       ├── layout/
│   │       ├── drawable/
│   │       └── xml/tv_app_searchable.xml
└── build.gradle.kts
```

### 8.2 TV Manifest Key Points
```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.garickbox.igruxa2.tv">

    <uses-feature android:name="android.software.leanback" android:required="true" />
    <uses-feature android:name="android.hardware.touchscreen" android:required="false" />
    <uses-feature android:name="android.hardware.gamepad" android:required="true" />
    
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />

    <application
        android:banner="@drawable/tv_banner"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:theme="@style/Theme.Leanback">
        
        <activity
            android:name=".TvMainActivity"
            android:exported="true"
            android:screenOrientation="landscape"
            android:theme="@style/Theme.Leanback.NoTitle">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
            </intent-filter>
        </activity>
        
        <activity
            android:name=".TvReceiverActivity"
            android:exported="false"
            android:screenOrientation="landscape"
            android:theme="@style/Theme.Leanback.Fullscreen" />
            
        <service
            android:name=".network.StreamReceiverService"
            android:exported="false"
            android:foregroundServiceType="mediaProjection" />
            
    </application>
</manifest>
```

---

## 9. DISCOVERY & PAIRING PROTOCOL

### 9.1 mDNS Service Advertisement (Phone)
```
Service Type: _igruxa._udp.local.
Port: 50000 (configurable)
TXT Records:
  version=2.0
  name=IGRUXA Phone
  deviceId=<SHA256(ANDROID_ID)>
  caps=video,h264,audio,adpcm,control,1000hz
  maxBitrate=20000000
  maxRes=1920x1080
  pubKey=<Base64(Curve25519_Public)>
```

### 9.2 Pairing Flow (QR Code)
```
1. Phone: Generate ephemeral Curve25519 keypair
2. Phone: Create pairing token:
   {
     "deviceId": "<phone_id>",
     "pubKey": "<base64_pubkey>",
     "nonce": "<random_32_bytes>",
     "timestamp": <unix_ms>,
     "port": 50000,
     "controlPort": 50001
   }
3. Phone: Encode as QR (Base64 URL-safe)
4. TV: Scan QR → Extract token
5. TV: Generate own keypair, compute shared secret (X25519)
6. TV: Send PairingRequest via UDP to phone:port
   {
     "type": "pair_request",
     "tvId": "<tv_id>",
     "tvPubKey": "<base64>",
     "tvNonce": "<random>",
     "caps": ["gamepad", "keyboard", "touch"]
   }
7. Phone: Verify nonce, compute shared secret
8. Phone: Send PairingResponse (encrypted with shared secret)
   {
     "type": "pair_response",
     "sessionKey": "<AES-256-GCM key>",
     "sessionId": "<uuid>",
     "approved": true
   }
9. Both: Derive session keys for video/audio/control channels
10. Stream starts
```

### 9.3 Stream Protocol (UDP, RTP-like)

```
Video Channel (Port 50000):
  RTP Header (12 bytes) + H.264 NAL Units (RFC 6184)
  SSRC = sessionId hash
  Timestamp = 90 kHz clock (presentation time)
  
Audio Channel (Port 50001):
  RTP Header + IMA ADPCM blocks (RFC 3551)
  Same SSRC, separate sequence space
  
Control Channel (Port 50002):
  Custom binary (ControllerPacket struct)
  Encrypted with sessionKey (AES-256-GCM)
  Nonce = sequence || timestamp
```

---

## 10. MIGRATION CHECKLIST (ARMSX2 → IGRUXA 2.0)

### Phase 1: Foundation (Week 1-2)
- [ ] Fork ARMSX2 repo → `igruxa2`
- [ ] Strip AppLovin / Yandex / Unity Ads (all `build.gradle`, `AndroidManifest`, ProGuard)
- [ ] Rename package: `com.m32bit.videogames` → `com.garickbox.igruxa2`
- [ ] Update `applicationId`, versionCode 200+
- [ ] Verify clean build (no ad SDKs)

### Phase 2: PCSX2 Native Bridge (Week 2-4)
- [ ] Add PCSX2 as git submodule (from ARMSX2 fork)
- [ ] Write `CMakeLists.txt` for PCSX2 + JNI bridge
- [ ] Implement `Pcsx2NativeBridge.kt` (JNI wrapper)
- [ ] Add `ConsoleSystem.PS2_NATIVE` with `coreSoName = "libpcsx2.so"`
- [ ] Test: Boot PS2 BIOS → Run game → Get frame

### Phase 3: Frame Provider & Encoder (Week 3-5)
- [ ] Implement `FrameProvider` (Vulkan external memory → NV12)
- [ ] Implement `LowLatencyH264Encoder` (MediaCodec)
- [ ] Implement `ImaAdpcmEncoder` (port from IGRUXA)
- [ ] Test: Encode 60 FPS → Decode locally → Verify quality

### Phase 4: UDP Transport & TV Client (Week 4-6)
- [ ] Implement `UdpStreamTransport` (pacing, FEC, stats)
- [ ] Build `igruxa2-tv-client` module
- [ ] Implement TV decoder (H.264 + ADPCM → SurfaceView + AudioTrack)
- [ ] Implement discovery (mDNS) + QR pairing
- [ ] Test: Phone → TV stream @ 1080p60

### Phase 5: Controller Back-Channel (Week 5-7)
- [ ] Implement `ControllerPacket` serialization
- [ ] TV: `GamepadForwarder` (KeyEvent → UDP)
- [ ] Phone: `ControllerReceiver` (UDP → `PortManager` → Core)
- [ ] Merge IGRUXA Port 1 logic into `PortManager`
- [ ] Test: TV gamepad → Phone → PCSX2 / Libretro

### Phase 6: Settings & UI Unification (Week 6-8)
- [ ] Port ARMSX2 `SettingsScope` + `GameDbOverrides` to IGRUXA 2.0
- [ ] Add `TvStreamingSettings` category
- [ ] Adopt ARMSX2 Compose screens (Library, Settings, Controller)
- [ ] Add Console Tabs (8-bit / 16-bit / PS1 / PS2 / Arcade)
- [ ] Implement Daisy Menu (OK = Filter/Aspect, Back = Full Menu)
- [ ] Implement SecondScreen → Virtual Gamepad + Stream Preview

### Phase 7: Features Polish (Week 8-10)
- [ ] Auto-download GPU drivers (Turnip/Mali/Exynos) — port ARMSX2 logic
- [ ] Texture Packs (Slang) + Shader Chain
- [ ] RetroAchievements integration
- [ ] Online Icons / Covers
- [ ] Game Catalog (203 games + GameROMs.ru parser from IGRUXA)
- [ ] BIOS Manager (unified PS2/PS1/Arcade)
- [ ] Save State UI (slots, auto-save, compression)
- [ ] Cheats / Patches / Widescreen (ARMSX2 DB + IGRUXA per-game)

### Phase 8: Testing & Release (Week 10-12)
- [ ] Device matrix testing (Snapdragon 8gen1/2/3, Dimensity 9000+, Exynos 2200+)
- [ ] TV matrix (Google TV, Android TV 12/13/14, Xiaomi/Philips/Sony)
- [ ] Latency benchmark (target < 50 ms)
- [ ] Battery/thermal testing (2h continuous)
- [ ] ProGuard/R8 optimization
- [ ] Sign with release keystore
- [ ] Publish to GitHub Releases + Play Store (internal test)

---

## 11. RISK MITIGATION

| Risk | Probability | Impact | Mitigation |
|------|-------------|--------|------------|
| PCSX2 JNI bridge crashes | High | Critical | Extensive logging, fallback to libretro pcsx_rearmed, crash reporting |
| Vulkan frame extraction fails on some GPUs | Medium | High | Fallback to OpenGL readback, software copy |
| MediaCodec encoder not available (old Android) | Low | High | MinSdk 26 (Android 8.0) — MediaCodec guaranteed |
| mDNS not working on some routers | Medium | Medium | Fallback: Broadcast + Manual IP entry |
| TV client rejected by Play Store (Leanback) | Low | Medium | Target Android TV 12+, test on emulator |
| Audio sync drift | Medium | High | NTP-like sync every 1s, resample on TV |
| Controller latency spikes | Medium | High | Priority UDP socket, QoS marking (DSCP EF) |
| ProGuard strips PCSX2 symbols | Medium | Medium | Explicit `-keep` rules for JNI classes |

---

## 12. FILE STRUCTURE (Final)

```
igruxa2/
├── .github/workflows/
│   ├── build.yml              # APK + TV Client build
│   ├── release.yml            # Sign & publish
│   └── test.yml               # Unit + Instrumented tests
├── app/                       # Phone App (Server)
│   ├── src/main/
│   │   ├── java/com/garickbox/igruxa2/
│   │   │   ├── core/
│   │   │   │   ├── ConsoleSystem.kt
│   │   │   │   ├── Pcsx2NativeBridge.kt
│   │   │   │   ├── LibretroBridge.kt
│   │   │   │   ├── FrameProvider.kt
│   │   │   │   ├── VideoEncoder.kt
│   │   │   │   ├── AudioEncoder.kt
│   │   │   │   ├── UdpTransport.kt
│   │   │   │   ├── ControllerBackchannel.kt
│   │   │   │   └── PortManager.kt
│   │   │   ├── ui/
│   │   │   │   ├── navigation/
│   │   │   │   ├── library/
│   │   │   │   ├── emulation/
│   │   │   │   ├── settings/
│   │   │   │   ├── controller/
│   │   │   │   ├── tvstreaming/
│   │   │   │   └── secondscreen/
│   │   │   ├── data/
│   │   │   │   ├── repository/
│   │   │   │   ├── room/
│   │   │   │   └── model/
│   │   │   ├── viewmodel/
│   │   │   └── MainApplication.kt
│   │   ├── cpp/
│   │   │   ├── CMakeLists.txt
│   │   │   ├── pcsx2_bridge.cpp
│   │   │   ├── pcsx2_jni.cpp
│   │   │   ├── frame_provider.cpp
│   │   │   ├── h264_encoder.cpp
│   │   │   ├── udp_transport.cpp
│   │   │   ├── audio_codec.cpp
│   │   │   └── controller_backchannel.cpp
│   │   ├── jniLibs/
│   │   │   ├── arm64-v8a/
│   │   │   │   ├── libpcsx2.so           # From PCSX2 build
│   │   │   │   ├── libpcsx_rearmed_libretro_android.so
│   │   │   │   ├── libgenesis_plus_gx_libretro_android.so
│   │   │   │   ├── ... (all libretro cores)
│   │   │   │   └── liblibretrodroid.so
│   │   │   └── armeabi-v7a/              # Optional 32-bit
│   │   └── res/
│   │       ├── values/themes.xml
│   │       ├── drawable/
│   │       └── xml/
│   └── build.gradle.kts
├── tv-client/                 # TV App (Client)
│   ├── src/main/
│   │   ├── java/com/garickbox/igruxa2/tv/
│   │   │   ├── TvReceiverActivity.kt
│   │   │   ├── TvMainActivity.kt
│   │   │   ├── decoder/
│   │   │   ├── network/
│   │   │   ├── input/
│   │   │   └── ui/
│   │   └── AndroidManifest.xml
│   └── build.gradle.kts
├── pcsx2/                     # Git Submodule (ARMSX2 PCSX2 fork)
├── gradle/
│   └── libs.versions.toml     # Version catalog
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── local.properties.example
├── PROGUARD_RULES/
│   ├── proguard-rules.pro
│   └── proguard-armsx2.pro
└── README.md
```

---

## 13. KEY ARMSX2 CODE REFERENCES (For Implementation)

### 13.1 Settings Classes (from `com.armsx2.config.*`)
```kotlin
// EmuCoreSettings — ALL EmuCore/* keys
data class EmuCoreSettings(
    val enablePatches: Boolean,
    val enableCheats: Boolean,
    val enableWideScreenPatches: Boolean,
    val enableGameFixes: Boolean,
    val enableFastBoot: Boolean,
    val enableNoInterlacingPatches: Boolean,
    val enablePINE: Boolean,
    val autoTune: Boolean,
    val hostFs: Boolean,
    val pineSlot: Int,
    // Speedhacks
    val eeCycleRate: Int,
    val eeCycleSkip: Int,
    val vuFlagHack: Boolean,
    val vuThread: Boolean,           // MTVU
    val fastCDVD: Boolean,
    val iopThread: Boolean,
    val iopThreadLag: Int,
    val vu1Instant: Boolean,
    val vuDeferredWrites: Boolean,
    val vuSkipStallSim: Boolean,
    val vuNeonFusions: Boolean,
    val dynamicEECycleRate: Boolean,
    // CPU
    val enableEE: Boolean,
    val enableVU0: Boolean,
    val enableVU1: Boolean,
    val enableVUAot: Boolean,
    val enableIOP: Boolean,
    val enableFastmem: Boolean,
    val fpuFullMode: Boolean,
    val fpuExactMode: Boolean,
    val fpuOverflow: Boolean,
    val fpuExtraOverflow: Boolean,
    // ... etc
)

// GraphicsSettings — Renderer, Upscaling, Shaders
data class GraphicsSettings(
    val renderer: String,                    // "Vulkan", "OpenGL", "Software"
    val useAngleOpenGL: Boolean,
    val gpuProfileOverride: String,          // "Auto", "Adreno", "Mali", "PowerVR"
    val aspectRatio: String,                 // "4:3", "16:9", "Stretch", "Custom"
    val customAspectRatio: Float,
    val integerScaling: Boolean,
    val upscaleMultiplier: Float,
    val upscaler: String,                    // "FSR", "CAS", "Anime4K", "xBR"
    val maxAnisotropy: Int,
    val triFilter: Boolean,
    val hwMipmap: Boolean,
    val filter: String,                      // "Nearest", "Bilinear", "Trilinear"
    val fxaa: Boolean,
    val fsrSharpness: Float,
    val casMode: String,                     // "Off", "Quality", "Balanced", "Performance"
    val casSharpness: Float,
    val sgsrSharpness: Float,
    val shadeBoost: Boolean,
    val shadeBoostBrightness: Float,
    val shadeBoostContrast: Float,
    val shadeBoostGamma: Float,
    val shadeBoostSaturation: Float,
    val tvShader: Boolean,
    val shaderChainEnabled: Boolean,
    val shaderChainPreset: String,
    val shaderChainParams: String,           // JSON
    // ... etc
)
```

### 13.2 SecondScreen (Dashboard Tiles)
```kotlin
// Tile types to adopt for TV Stream Preview + Virtual Gamepad
enum class SecondScreenTileType {
    COVER,              // Game cover art
    TITLE,              // Game title
    FPS,                // Current FPS
    VPS,                // Virtual FPS (speed %)
    FRAME_TIME,         // Frame time graph
    CPU_LOAD,           // CPU %
    CPU_TEMP,           // CPU temp
    GPU_LOAD,           // GPU %
    GPU_TEMP,           // GPU temp
    GS_LOAD,            // GS thread %
    BATTERY,            // Phone battery
    BATTERY_TEMP,       // Battery temp
    CLOCK,              // Current time
    ACHIEVEMENTS,       // RA progress
    RA_POINTS,          // RA points
    RA_RECENT,          // Recent achievements
    ASPECT,             // Current aspect ratio
    SLOT,               // Save state slot
    SPEED,              // Emulation speed %
    MACRO_1..4,         // Custom macros
    PRESENCE,           // "Controller connected"
    NOT_HERE,           // Placeholder
    HIDE                // Hidden
}

// For TV Streaming: add STREAM_PREVIEW, LATENCY_STATS, BITRATE_GRAPH
```

### 13.3 TouchControls (Virtual Gamepad)
```kotlin
// Adopt entirely — this is superior to IGRUXA's MultiTouchGamepadView
data class TouchControlProfile(
    val id: String,
    val name: String,
    val layout: TouchLayout,
    val opacity: Float = 0.7f,
    val scale: Float = 1.0f,
    val hapticsLevel: Int = 2,
    val analogsVisible: Boolean = true,
    val macros: List<MacroDefinition> = emptyList()
)

data class TouchLayout(
    val buttons: List<TouchButton>,
    val sticks: List<TouchStick>,
    val triggers: List<TouchTrigger>,
    val macros: List<TouchMacro>
)

data class TouchButton(
    val id: String,
    val action: ControllerAction,    // Maps to PadButtons / Ps1Buttons
    val x: Float, val y: Float,      // Normalized 0-1
    val width: Float, val height: Float,
    val icon: String,                // Vector drawable name
    val longPressAction: ControllerAction?
)

data class TouchStick(
    val id: String,
    val axisX: ControllerAxis,       // LX, RX
    val axisY: ControllerAxis,       // LY, RY
    val x: Float, val y: Float,
    val radius: Float,
    val deadzone: Float = 0.15f,
    val sensitivity: Float = 1.0f,
    val snapBack: Boolean = true
)
```

---

## 14. LAUNCH CRITERIA (Definition of Done)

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

## 15. FUTURE EXTENSIONS (Post-Launch)

| Feature | Description |
|---------|-------------|
| **Multi-TV** | Stream to multiple TVs simultaneously (split-screen co-op) |
| **Cloud Save Sync** | Google Drive / Self-hosted sync for saves, states, settings |
| **Netplay** | P2P UDP netplay via libretro `retro_netplay` + custom signaling |
| **Game Streaming (Remote Play)** | Phone as server → Any device with browser (WebRTC) |
| **AI Upscaling** | Local ESRGAN / RealESRGAN for texture upscale |
| **Voice Chat** | Opus audio back-channel for co-op |
| **Tournament Mode** | Deterministic replay, frame-perfect input recording |
| **Accessibility** | Screen reader, high contrast, one-handed layouts |

---

*Document Version: 1.0*
*Created: 2026-12-18*
*Author: IGRUXA 2.0 Architecture Team*
*Status: **READY FOR IMPLEMENTATION***
