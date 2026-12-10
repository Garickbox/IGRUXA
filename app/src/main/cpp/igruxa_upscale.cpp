#include <algorithm>
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#include <GLES3/gl3.h>
#include <jni.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <sys/mman.h>
#include <unistd.h>
#include <cerrno>
#include <chrono>
#include <cctype>
#include <cstdio>
#include <ctime>
#include <dirent.h>
#include <unordered_map>
#include <sched.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "IGRUXA_UPSCALE", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "IGRUXA_UPSCALE", __VA_ARGS__)
static std::atomic<JavaVM*> g_androidJavaVm{nullptr};
static std::atomic<AAssetManager*> g_androidAssetManager{nullptr};
static jobject g_assetManagerGlobalRef = nullptr;

// ----------------------------------------------------------------------------
// PS2 (Play!) Audio Ring Buffer Hook + GLES3/EE Telemetry + Last Error
// ----------------------------------------------------------------------------
namespace {

constexpr size_t kAudioRingCapFrames = 16384;       // ~371 ms stereo @ 44.1 kHz
constexpr size_t kAudioMaxBacklogFrames = 7056;     // ~160 ms cap to keep A/V synced
constexpr size_t kAudioDrainMaxFrames = 2205;       // ~50 ms max batch per retro_run

struct AudioRingState {
    std::mutex mutex;
    int16_t ring[kAudioRingCapFrames * 2]{};
    size_t head = 0;
    size_t tail = 0;
    size_t count = 0;
    std::vector<int16_t> drainScratch;

    void** writeSlot = nullptr;
    void* origWrite = nullptr;
    void** resetSlot = nullptr;
    void* origReset = nullptr;
    std::atomic<bool> hookActive{false};
    std::atomic<uint64_t> drops{0};
    std::atomic<uint32_t> queuedFrames{0};
};

struct PerfMonitor {
    std::mutex metaMutex;
    std::string rendererName;
    std::string lastError;
    std::atomic<bool> rendererCaptured{false};
    std::atomic<bool> gameConfigBound{false};
    std::atomic<bool> hwGlesActive{false};

    std::atomic<int64_t> fpsX10{0};
    std::atomic<int64_t> runHzX10{0};
    std::atomic<int64_t> emuAvgUs{0};
    std::atomic<int64_t> emuMaxUs{0};
    std::atomic<int64_t> glAvgUs{0};
    std::atomic<int64_t> cpuAvgUs{0};
    std::atomic<int64_t> preCbAvgUs{0};

    uint64_t windowFrames = 0;
    int64_t windowStartNs = 0;
    int64_t emuSumUs = 0;
    int64_t glSumUs = 0;
    int64_t cpuSumUs = 0;
    int64_t preCbSumUs = 0;
    int64_t emuMaxWindowUs = 0;
    uint64_t runSamples = 0;
    int64_t glTickAccumUs = 0;
    int64_t runStartNs = 0;
    int64_t firstCbUs = -1;

    std::mutex procMutex;
    std::unordered_map<int, uint64_t> prevThreadTicks;
    int64_t prevProcSampleNs = 0;
};

struct Ps2PerfTuner {
    using SetEeScaleFn = void (*)(void*, uint32_t, uint32_t);
    using GetGsHandlerFn = void* (*)(void*);
    using SetDrawEnabledFn = void (*)(void*, bool);
    using VmVoidFn = void (*)(void*);

    std::mutex vmMutex;
    void* vm = nullptr;
    SetEeScaleFn setEeScale = nullptr;
    GetGsHandlerFn getGsHandler = nullptr;
    SetDrawEnabledFn setDrawEnabled = nullptr;

    void** slotCreate = nullptr; void* origCreate = nullptr;
    void** slotResume = nullptr; void* origResume = nullptr;
    void** slotD2 = nullptr;     void* origD2 = nullptr;
    void** slotD0 = nullptr;     void* origD0 = nullptr;
    std::atomic<bool> hooksActive{false};

    std::atomic<int> mode{1};         // 0=OFF(100%), 1=AUTO, 2=TURBO
    std::atomic<int> eePct{100};
    std::atomic<int> gsDrawPct{100};  // 100=all, 67=2/3, 50=1/2

    int eeLevel = 0;                  // 0:1/1, 1:3/4, 2:2/3, 3:3/5, 4:1/2
    int gsSkipMode = 0;               // 0:none, 1:skip 1-in-3, 2:skip 1-in-2
    int warmupWindows = 0;
    int lowFpsStreak = 0;
    int highFpsStreak = 0;
    int gsSlowStreak = 0;
    int gsFastStreak = 0;
    uint64_t drawSeq = 0;
    int lastDrawSent = -1;
};

AudioRingState g_audioRing;
PerfMonitor g_perf;
Ps2PerfTuner g_ps2Tune;

struct SolaAudioState {
    static constexpr size_t kWin = 1024;
    static constexpr size_t kOv = 256;
    static constexpr size_t kHop = kWin - kOv; // 768 frames (~17.4 ms)
    static constexpr size_t kSearch = 128;
    static constexpr size_t kTargetRaw = 2205; // ~50 ms raw cushion
    static constexpr size_t kMaxDrain = 4410;  // ~100 ms max per retro_run

    double cursor = 0.0;
    double rate = 1.0;
    double emaIn = 0.0;
    double emaWallFrames = 0.0;
    uint64_t writtenFrames = 0;
    uint64_t lastWrittenSeen = 0;
    uint64_t totalSentFrames = 0;
    int16_t prevTail[kOv * 2]{};
    bool hasPrevTail = false;
    int16_t lastL = 0;
    int16_t lastR = 0;
    std::vector<int16_t> outFifo;
    std::atomic<int> ratePct{100};
};

struct CpuAffinityState {
    std::atomic<bool> initialized{false};
    std::atomic<bool> enabled{false};
    std::atomic<bool> active{false};
    cpu_set_t ps2VmSet{};
    cpu_set_t glSet{};
    cpu_set_t littleSet{};
    uint64_t lastScanTick = 0;
};

SolaAudioState g_sola;
CpuAffinityState g_cpuAff;

void sola_reset_locked() {
    g_sola.cursor = 0.0;
    g_sola.rate = 1.0;
    g_sola.emaIn = 0.0;
    g_sola.emaWallFrames = 0.0;
    g_sola.writtenFrames = 0;
    g_sola.lastWrittenSeen = 0;
    g_sola.totalSentFrames = 0;
    g_sola.hasPrevTail = false;
    g_sola.lastL = 0;
    g_sola.lastR = 0;
    g_sola.outFifo.clear();
    std::memset(g_sola.prevTail, 0, sizeof(g_sola.prevTail));
    g_sola.ratePct.store(100, std::memory_order_relaxed);
}

void set_last_error(const char* msg) {
    if (!msg || !*msg) return;
    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
    g_perf.lastError = msg;
}

void clear_last_error() {
    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
    g_perf.lastError.clear();
}

void reset_perf_monitor() {
    g_perf.fpsX10.store(0, std::memory_order_relaxed);
    g_perf.runHzX10.store(0, std::memory_order_relaxed);
    g_perf.emuAvgUs.store(0, std::memory_order_relaxed);
    g_perf.emuMaxUs.store(0, std::memory_order_relaxed);
    g_perf.glAvgUs.store(0, std::memory_order_relaxed);
    g_perf.cpuAvgUs.store(0, std::memory_order_relaxed);
    g_perf.preCbAvgUs.store(0, std::memory_order_relaxed);
    g_perf.hwGlesActive.store(false, std::memory_order_relaxed);
    g_perf.windowFrames = 0;
    g_perf.windowStartNs = 0;
    g_perf.emuSumUs = 0;
    g_perf.glSumUs = 0;
    g_perf.cpuSumUs = 0;
    g_perf.preCbSumUs = 0;
    g_perf.emuMaxWindowUs = 0;
    g_perf.runSamples = 0;
    g_perf.glTickAccumUs = 0;
    g_perf.runStartNs = 0;
    g_perf.firstCbUs = -1;
    std::lock_guard<std::mutex> lk(g_perf.procMutex);
    g_perf.prevThreadTicks.clear();
    g_perf.prevProcSampleNs = 0;
}

void clear_audio_ring() {
    std::lock_guard<std::mutex> lk(g_audioRing.mutex);
    g_audioRing.head = 0;
    g_audioRing.tail = 0;
    g_audioRing.count = 0;
    g_audioRing.queuedFrames.store(0, std::memory_order_relaxed);
    sola_reset_locked();
}

void hooked_csound_reset(void* /*self*/) {
    clear_audio_ring();
}

void hooked_csound_write(void* /*self*/, int16_t* buffer, unsigned int sampleCount, unsigned int /*sampleRate*/) {
    if (!buffer || sampleCount < 2) return;
    const size_t incomingFrames = static_cast<size_t>(sampleCount) / 2u;
    std::lock_guard<std::mutex> lk(g_audioRing.mutex);
    if (incomingFrames >= kAudioMaxBacklogFrames) {
        const size_t skip = incomingFrames - kAudioMaxBacklogFrames;
        g_audioRing.drops.fetch_add(static_cast<uint64_t>(g_audioRing.count + skip), std::memory_order_relaxed);
        g_audioRing.head = 0;
        g_audioRing.tail = 0;
        g_audioRing.count = 0;
        const int16_t* src = buffer + skip * 2u;
        std::memcpy(g_audioRing.ring, src, kAudioMaxBacklogFrames * 2u * sizeof(int16_t));
        g_audioRing.head = kAudioMaxBacklogFrames;
        g_audioRing.count = kAudioMaxBacklogFrames;
        g_audioRing.queuedFrames.store(static_cast<uint32_t>(g_audioRing.count), std::memory_order_relaxed);
        return;
    }
    if (g_audioRing.count + incomingFrames > kAudioMaxBacklogFrames) {
        const size_t overflow = (g_audioRing.count + incomingFrames) - kAudioMaxBacklogFrames;
        const size_t drop = std::min(overflow, g_audioRing.count);
        g_audioRing.tail = (g_audioRing.tail + drop) % kAudioRingCapFrames;
        g_audioRing.count -= drop;
        g_audioRing.drops.fetch_add(static_cast<uint64_t>(drop), std::memory_order_relaxed);
    }
    const size_t firstPart = std::min(incomingFrames, kAudioRingCapFrames - g_audioRing.head);
    std::memcpy(g_audioRing.ring + g_audioRing.head * 2u, buffer, firstPart * 2u * sizeof(int16_t));
    if (incomingFrames > firstPart) {
        const size_t secondPart = incomingFrames - firstPart;
        std::memcpy(g_audioRing.ring, buffer + firstPart * 2u, secondPart * 2u * sizeof(int16_t));
    }
    g_audioRing.head = (g_audioRing.head + incomingFrames) % kAudioRingCapFrames;
    g_audioRing.count += incomingFrames;
    g_audioRing.queuedFrames.store(static_cast<uint32_t>(g_audioRing.count), std::memory_order_relaxed);
}

bool set_page_writable(void* addr, bool writable) {
    const long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) return false;
    const uintptr_t p = reinterpret_cast<uintptr_t>(addr);
    const uintptr_t start = p & ~(static_cast<uintptr_t>(pageSize) - 1u);
    const uintptr_t end = (p + sizeof(void*) + static_cast<uintptr_t>(pageSize) - 1u) & ~(static_cast<uintptr_t>(pageSize) - 1u);
    const int prot = writable ? (PROT_READ | PROT_WRITE) : PROT_READ;
    if (mprotect(reinterpret_cast<void*>(start), static_cast<size_t>(end - start), prot) != 0) {
        LOGE("mprotect failed (%d): %s", errno, strerror(errno));
        return false;
    }
    return true;
}

void install_audio_ring_hook(void* coreHandle) {
    if (!coreHandle || g_audioRing.hookActive.load(std::memory_order_acquire)) return;
    void** vtable = reinterpret_cast<void**>(dlsym(coreHandle, "_ZTV14CSH_LibreAudio"));
    void* symWrite = dlsym(coreHandle, "_ZN14CSH_LibreAudio5WriteEPsjj");
    if (!symWrite) symWrite = dlsym(coreHandle, "_ZN14CSH_LibreAudio5WriteEPtjj");
    void* symReset = dlsym(coreHandle, "_ZN14CSH_LibreAudio5ResetEv");
    if (!vtable || !symWrite) {
        LOGI("CSH_LibreAudio vtable symbols unavailable; keeping default audio path");
        return;
    }
    void** foundWriteSlot = nullptr;
    void** foundResetSlot = nullptr;
    for (int i = 2; i < 12; ++i) {
        if (vtable[i] == symWrite) foundWriteSlot = &vtable[i];
        if (symReset && vtable[i] == symReset) foundResetSlot = &vtable[i];
    }
    if (!foundWriteSlot) {
        LOGI("CSH_LibreAudio::Write vtable slot not matched");
        return;
    }
    if (!set_page_writable(foundWriteSlot, true)) return;
    g_audioRing.writeSlot = foundWriteSlot;
    g_audioRing.origWrite = *foundWriteSlot;
    *foundWriteSlot = reinterpret_cast<void*>(&hooked_csound_write);
    if (foundResetSlot) {
        g_audioRing.resetSlot = foundResetSlot;
        g_audioRing.origReset = *foundResetSlot;
        *foundResetSlot = reinterpret_cast<void*>(&hooked_csound_reset);
    }
    set_page_writable(foundWriteSlot, false);
    g_audioRing.drops.store(0, std::memory_order_relaxed);
    clear_audio_ring();
    g_audioRing.hookActive.store(true, std::memory_order_release);
    LOGI("Installed zero-drop CSH_LibreAudio ring hook");
}

void ps2_tuner_apply_ee_level_locked(int level) {
    static constexpr uint32_t kNum[5] = {1u, 3u, 2u, 3u, 1u};
    static constexpr uint32_t kDen[5] = {1u, 4u, 3u, 5u, 2u};
    static constexpr int kPct[5]      = {100, 75, 66, 60, 50};
    if (level < 0) level = 0;
    if (level > 4) level = 4;
    g_ps2Tune.eeLevel = level;
    g_ps2Tune.eePct.store(kPct[level], std::memory_order_relaxed);
    if (g_ps2Tune.vm && g_ps2Tune.setEeScale) {
        g_ps2Tune.setEeScale(g_ps2Tune.vm, kNum[level], kDen[level]);
    }
}

void ps2_tuner_reset_dynamic_state() {
    std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
    g_ps2Tune.eeLevel = 0;
    g_ps2Tune.gsSkipMode = 0;
    g_ps2Tune.warmupWindows = 0;
    g_ps2Tune.lowFpsStreak = 0;
    g_ps2Tune.highFpsStreak = 0;
    g_ps2Tune.gsSlowStreak = 0;
    g_ps2Tune.gsFastStreak = 0;
    g_ps2Tune.drawSeq = 0;
    g_ps2Tune.lastDrawSent = -1;
    g_ps2Tune.eePct.store(100, std::memory_order_relaxed);
    g_ps2Tune.gsDrawPct.store(100, std::memory_order_relaxed);
}

void hooked_cps2vm_create_vm(void* self) {
    Ps2PerfTuner::VmVoidFn orig = reinterpret_cast<Ps2PerfTuner::VmVoidFn>(g_ps2Tune.origCreate);
    if (orig) orig(self);
    {
        std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
        g_ps2Tune.vm = self;
        g_ps2Tune.lastDrawSent = -1;
    }
    if (g_cpuAff.enabled.load(std::memory_order_acquire)) {
        sched_setaffinity(0, sizeof(cpu_set_t), &g_cpuAff.ps2VmSet);
    }
}

void hooked_cps2vm_resume(void* self) {
    {
        std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
        g_ps2Tune.vm = self;
    }
    if (g_cpuAff.enabled.load(std::memory_order_acquire)) {
        sched_setaffinity(0, sizeof(cpu_set_t), &g_cpuAff.ps2VmSet);
    }
    Ps2PerfTuner::VmVoidFn orig = reinterpret_cast<Ps2PerfTuner::VmVoidFn>(g_ps2Tune.origResume);
    if (orig) orig(self);
}

void hooked_cps2vm_d2(void* self) {
    {
        std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
        if (g_ps2Tune.vm == self) g_ps2Tune.vm = nullptr;
    }
    Ps2PerfTuner::VmVoidFn orig = reinterpret_cast<Ps2PerfTuner::VmVoidFn>(g_ps2Tune.origD2);
    if (orig) orig(self);
}

void hooked_cps2vm_d0(void* self) {
    {
        std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
        if (g_ps2Tune.vm == self) g_ps2Tune.vm = nullptr;
    }
    Ps2PerfTuner::VmVoidFn orig = reinterpret_cast<Ps2PerfTuner::VmVoidFn>(g_ps2Tune.origD0);
    if (orig) orig(self);
}

void install_ps2_perf_hooks(void* coreHandle) {
    if (!coreHandle || g_ps2Tune.hooksActive.load(std::memory_order_acquire)) return;
    g_ps2Tune.setEeScale = reinterpret_cast<Ps2PerfTuner::SetEeScaleFn>(
        dlsym(coreHandle, "_ZN6CPS2VM19SetEeFrequencyScaleEjj")
    );
    g_ps2Tune.getGsHandler = reinterpret_cast<Ps2PerfTuner::GetGsHandlerFn>(
        dlsym(coreHandle, "_ZN6CPS2VM12GetGSHandlerEv")
    );
    g_ps2Tune.setDrawEnabled = reinterpret_cast<Ps2PerfTuner::SetDrawEnabledFn>(
        dlsym(coreHandle, "_ZN10CGSHandler14SetDrawEnabledEb")
    );
    void** vtable = reinterpret_cast<void**>(dlsym(coreHandle, "_ZTV6CPS2VM"));
    void* symCreate = dlsym(coreHandle, "_ZN6CPS2VM8CreateVMEv");
    void* symResume = dlsym(coreHandle, "_ZN6CPS2VM6ResumeEv");
    void* symD2 = dlsym(coreHandle, "_ZN6CPS2VMD2Ev");
    void* symD0 = dlsym(coreHandle, "_ZN6CPS2VMD0Ev");
    if (!vtable || !symResume) return;

    for (int i = 2; i < 16; ++i) {
        if (symCreate && vtable[i] == symCreate) g_ps2Tune.slotCreate = &vtable[i];
        if (vtable[i] == symResume) g_ps2Tune.slotResume = &vtable[i];
        if (symD2 && vtable[i] == symD2) g_ps2Tune.slotD2 = &vtable[i];
        if (symD0 && vtable[i] == symD0) g_ps2Tune.slotD0 = &vtable[i];
    }
    if (!g_ps2Tune.slotResume) return;
    if (!set_page_writable(g_ps2Tune.slotResume, true)) return;
    if (g_ps2Tune.slotCreate) {
        set_page_writable(g_ps2Tune.slotCreate, true);
        g_ps2Tune.origCreate = *g_ps2Tune.slotCreate;
        *g_ps2Tune.slotCreate = reinterpret_cast<void*>(&hooked_cps2vm_create_vm);
    }
    g_ps2Tune.origResume = *g_ps2Tune.slotResume;
    *g_ps2Tune.slotResume = reinterpret_cast<void*>(&hooked_cps2vm_resume);
    if (g_ps2Tune.slotD2) {
        set_page_writable(g_ps2Tune.slotD2, true);
        g_ps2Tune.origD2 = *g_ps2Tune.slotD2;
        *g_ps2Tune.slotD2 = reinterpret_cast<void*>(&hooked_cps2vm_d2);
    }
    if (g_ps2Tune.slotD0) {
        set_page_writable(g_ps2Tune.slotD0, true);
        g_ps2Tune.origD0 = *g_ps2Tune.slotD0;
        *g_ps2Tune.slotD0 = reinterpret_cast<void*>(&hooked_cps2vm_d0);
    }
    set_page_writable(g_ps2Tune.slotResume, false);
    ps2_tuner_reset_dynamic_state();
    g_ps2Tune.hooksActive.store(true, std::memory_order_release);
    LOGI("Installed adaptive PS2 EE/GS optimizer hooks (eeScale=%p, drawEn=%p)",
         reinterpret_cast<void*>(g_ps2Tune.setEeScale),
         reinterpret_cast<void*>(g_ps2Tune.setDrawEnabled));
}

void uninstall_ps2_perf_hooks() {
    {
        std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
        g_ps2Tune.vm = nullptr;
    }
    if (!g_ps2Tune.hooksActive.exchange(false, std::memory_order_acq_rel)) return;
    auto restoreSlot = [](void** slot, void* orig) {
        if (slot && orig && set_page_writable(slot, true)) {
            *slot = orig;
            set_page_writable(slot, false);
        }
    };
    restoreSlot(g_ps2Tune.slotCreate, g_ps2Tune.origCreate);
    restoreSlot(g_ps2Tune.slotResume, g_ps2Tune.origResume);
    restoreSlot(g_ps2Tune.slotD2, g_ps2Tune.origD2);
    restoreSlot(g_ps2Tune.slotD0, g_ps2Tune.origD0);
    g_ps2Tune.slotCreate = nullptr; g_ps2Tune.origCreate = nullptr;
    g_ps2Tune.slotResume = nullptr; g_ps2Tune.origResume = nullptr;
    g_ps2Tune.slotD2 = nullptr;     g_ps2Tune.origD2 = nullptr;
    g_ps2Tune.slotD0 = nullptr;     g_ps2Tune.origD0 = nullptr;
    ps2_tuner_reset_dynamic_state();
}

void ps2_tuner_before_retro_run() {
    if (!g_ps2Tune.hooksActive.load(std::memory_order_relaxed)) return;
    std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
    if (!g_ps2Tune.vm || !g_ps2Tune.getGsHandler || !g_ps2Tune.setDrawEnabled) return;
    void* gs = g_ps2Tune.getGsHandler(g_ps2Tune.vm);
    if (!gs) return;
    const int mode = g_ps2Tune.mode.load(std::memory_order_relaxed);
    const int skipMode = (mode == 0) ? 0 : g_ps2Tune.gsSkipMode;
    bool drawThis = true;
    if (skipMode == 1) {
        drawThis = (g_ps2Tune.drawSeq % 3u) != 2u;
    } else if (skipMode >= 2) {
        drawThis = (g_ps2Tune.drawSeq % 2u) == 0u;
    }
    g_ps2Tune.drawSeq++;
    const int want = drawThis ? 1 : 0;
    if (want != g_ps2Tune.lastDrawSent) {
        g_ps2Tune.setDrawEnabled(gs, drawThis);
        g_ps2Tune.lastDrawSent = want;
    }
}

void ps2_tuner_on_window(int64_t fps10, int64_t wallAvgUs, int64_t cpuAvgUs) {
    if (!g_ps2Tune.hooksActive.load(std::memory_order_relaxed)) return;
    std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
    if (!g_ps2Tune.vm || !g_ps2Tune.setEeScale) return;

    const int mode = g_ps2Tune.mode.load(std::memory_order_relaxed);
    if (mode == 0) {
        if (g_ps2Tune.eeLevel != 0) ps2_tuner_apply_ee_level_locked(0);
        if (g_ps2Tune.gsSkipMode != 0) {
            g_ps2Tune.gsSkipMode = 0;
            g_ps2Tune.gsDrawPct.store(100, std::memory_order_relaxed);
        }
        return;
    }
    if (g_ps2Tune.warmupWindows < 4) {
        g_ps2Tune.warmupWindows++;
        return;
    }

    const int maxEeLevel = 4;
    const int downFpsThresh = (mode == 2) ? 530 : 480;
    if (fps10 < downFpsThresh && wallAvgUs > 20500) {
        g_ps2Tune.highFpsStreak = 0;
        g_ps2Tune.lowFpsStreak++;
        const int needStreak = (mode == 2) ? 2 : 3;
        if (g_ps2Tune.lowFpsStreak >= needStreak && g_ps2Tune.eeLevel < maxEeLevel) {
            const int step = (mode == 2 && g_ps2Tune.eeLevel == 0) ? 2 : (g_ps2Tune.eeLevel + 1);
            ps2_tuner_apply_ee_level_locked(std::min(step, maxEeLevel));
            g_ps2Tune.lowFpsStreak = 0;
        }
    } else if (fps10 >= 575 && cpuAvgUs < 15500) {
        g_ps2Tune.lowFpsStreak = 0;
        g_ps2Tune.highFpsStreak++;
        if (g_ps2Tune.highFpsStreak >= 6 && g_ps2Tune.eeLevel > 0) {
            ps2_tuner_apply_ee_level_locked(g_ps2Tune.eeLevel - 1);
            g_ps2Tune.highFpsStreak = 0;
        }
    } else {
        g_ps2Tune.lowFpsStreak = 0;
        g_ps2Tune.highFpsStreak = 0;
    }

    const int maxSkipMode = 2;
    const int64_t waitAvgUs = (wallAvgUs > cpuAvgUs) ? (wallAvgUs - cpuAvgUs) : 0;
    const int skipFpsThresh = (mode == 2) ? 510 : 440;
    if (g_ps2Tune.eeLevel >= 2 && fps10 < skipFpsThresh && (cpuAvgUs >= 17000 || waitAvgUs >= 6000)) {
        g_ps2Tune.gsFastStreak = 0;
        g_ps2Tune.gsSlowStreak++;
        const int needGsStreak = (mode == 2) ? 2 : 3;
        if (g_ps2Tune.gsSlowStreak >= needGsStreak) {
            int targetSkip = g_ps2Tune.gsSkipMode;
            if (g_ps2Tune.gsSkipMode == 0) {
                targetSkip = (mode == 2) ? 2 : 1;
            } else if (fps10 < skipFpsThresh) {
                targetSkip = 2;
            }
            targetSkip = std::min(targetSkip, maxSkipMode);
            if (targetSkip != g_ps2Tune.gsSkipMode) {
                g_ps2Tune.gsSkipMode = targetSkip;
                g_ps2Tune.gsDrawPct.store(targetSkip == 2 ? 50 : (targetSkip == 1 ? 67 : 100), std::memory_order_relaxed);
            }
            g_ps2Tune.gsSlowStreak = 0;
        }
    } else if (fps10 >= 540) {
        g_ps2Tune.gsSlowStreak = 0;
        g_ps2Tune.gsFastStreak++;
        if (g_ps2Tune.gsFastStreak >= 5 && g_ps2Tune.gsSkipMode > 0) {
            g_ps2Tune.gsSkipMode--;
            g_ps2Tune.gsDrawPct.store(g_ps2Tune.gsSkipMode == 1 ? 67 : 100, std::memory_order_relaxed);
            g_ps2Tune.gsFastStreak = 0;
        }
    } else {
        g_ps2Tune.gsSlowStreak = 0;
        g_ps2Tune.gsFastStreak = 0;
    }
}

void init_cpu_topology_once() {
    if (g_cpuAff.initialized.exchange(true, std::memory_order_acq_rel)) return;
    long ncpu = sysconf(_SC_NPROCESSORS_CONF);
    if (ncpu <= 1) return;
    if (ncpu > 16) ncpu = 16;

    long freqs[16]{};
    long maxKhz = 0;
    for (long c = 0; c < ncpu; ++c) {
        char path[96];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%ld/cpufreq/cpuinfo_max_freq", c);
        FILE* fp = std::fopen(path, "r");
        if (!fp) continue;
        long khz = 0;
        if (std::fscanf(fp, "%ld", &khz) == 1 && khz > 0) {
            freqs[c] = khz;
            if (khz > maxKhz) maxKhz = khz;
        }
        std::fclose(fp);
    }
    if (maxKhz <= 0) return;

    const long bigThresh = (maxKhz * 85L) / 100L;
    std::vector<int> bigCpus;
    std::vector<int> littleCpus;
    for (long c = 0; c < ncpu; ++c) {
        if (freqs[c] <= 0) continue;
        if (freqs[c] >= bigThresh) bigCpus.push_back(static_cast<int>(c));
        else littleCpus.push_back(static_cast<int>(c));
    }
    if (bigCpus.empty() || littleCpus.empty()) return;

    CPU_ZERO(&g_cpuAff.ps2VmSet);
    CPU_ZERO(&g_cpuAff.glSet);
    CPU_ZERO(&g_cpuAff.littleSet);
    for (int c : littleCpus) CPU_SET(c, &g_cpuAff.littleSet);

    if (bigCpus.size() == 2 && freqs[bigCpus[0]] == freqs[bigCpus[1]]) {
        CPU_SET(bigCpus[0], &g_cpuAff.ps2VmSet);
        CPU_SET(bigCpus[1], &g_cpuAff.glSet);
    } else {
        for (int c : bigCpus) {
            CPU_SET(c, &g_cpuAff.ps2VmSet);
            CPU_SET(c, &g_cpuAff.glSet);
        }
    }
    g_cpuAff.enabled.store(true, std::memory_order_release);
    LOGI("CPU big.LITTLE pinning ready: big=%zu little=%zu (max=%ld MHz)",
         bigCpus.size(), littleCpus.size(), maxKhz / 1000L);
}

void cpu_affinity_tick(uint64_t frameTick) {
    init_cpu_topology_once();
    if (!g_cpuAff.enabled.load(std::memory_order_acquire)) return;
    if (frameTick != 2 && (frameTick - g_cpuAff.lastScanTick) < 120u) return;
    g_cpuAff.lastScanTick = frameTick;

    sched_setaffinity(0, sizeof(cpu_set_t), &g_cpuAff.glSet);

    const int mainPid = static_cast<int>(getpid());
    DIR* dir = opendir("/proc/self/task");
    if (!dir) return;
    struct dirent* ent = nullptr;
    while ((ent = readdir(dir)) != nullptr) {
        if (!std::isdigit(static_cast<unsigned char>(ent->d_name[0]))) continue;
        const int tid = std::atoi(ent->d_name);
        if (tid <= 0) continue;
        if (tid == mainPid) {
            sched_setaffinity(tid, sizeof(cpu_set_t), &g_cpuAff.littleSet);
            continue;
        }
        char commPath[96];
        std::snprintf(commPath, sizeof(commPath), "/proc/self/task/%d/comm", tid);
        FILE* fp = std::fopen(commPath, "r");
        if (!fp) continue;
        char comm[64]{};
        const char* ok = std::fgets(comm, sizeof(comm), fp);
        std::fclose(fp);
        if (!ok) continue;

        if (std::strncmp(comm, "PS2VM", 5) == 0) {
            sched_setaffinity(tid, sizeof(cpu_set_t), &g_cpuAff.ps2VmSet);
        } else if (
            std::strncmp(comm, "RenderThread", 12) == 0 ||
            std::strncmp(comm, "hwui", 4) == 0 ||
            std::strncmp(comm, "AudioTrack", 10) == 0 ||
            std::strncmp(comm, "AAudio", 6) == 0 ||
            std::strncmp(comm, "oboe", 4) == 0 ||
            std::strncmp(comm, "Binder", 6) == 0 ||
            std::strncmp(comm, "binder:", 7) == 0 ||
            std::strncmp(comm, "AsyncTask", 9) == 0 ||
            std::strncmp(comm, "OkHttp", 6) == 0 ||
            std::strncmp(comm, "Finalizer", 9) == 0 ||
            std::strncmp(comm, "HeapTask", 8) == 0 ||
            std::strncmp(comm, "ReferenceQueue", 14) == 0 ||
            std::strncmp(comm, "Jit thread", 10) == 0
        ) {
            sched_setaffinity(tid, sizeof(cpu_set_t), &g_cpuAff.littleSet);
        }
    }
    closedir(dir);
    g_cpuAff.active.store(true, std::memory_order_relaxed);
}

void sola_drain_and_send(int64_t wallUs, size_t (*sendBatch)(const int16_t*, size_t)) {
    if (!g_audioRing.hookActive.load(std::memory_order_acquire) || !sendBatch) return;
    if (wallUs < 1000LL) wallUs = 1000LL;
    if (wallUs > 100000LL) wallUs = 100000LL;

    size_t toSend = 0;
    {
        std::lock_guard<std::mutex> lk(g_audioRing.mutex);
        const uint64_t inAdded = (g_sola.writtenFrames >= g_sola.lastWrittenSeen)
            ? (g_sola.writtenFrames - g_sola.lastWrittenSeen)
            : 0ULL;
        g_sola.lastWrittenSeen = g_sola.writtenFrames;

        const double wallFrames = (static_cast<double>(wallUs) * 44.1) / 1000.0;
        if (inAdded > 0 && wallUs >= 3000LL) {
            if (g_sola.emaWallFrames <= 0.0) {
                g_sola.emaIn = static_cast<double>(inAdded);
                g_sola.emaWallFrames = wallFrames;
            } else {
                g_sola.emaIn = 0.88 * g_sola.emaIn + 0.12 * static_cast<double>(inAdded);
                g_sola.emaWallFrames = 0.88 * g_sola.emaWallFrames + 0.12 * wallFrames;
            }
        }

        const size_t rawCount = g_audioRing.count;
        const double baseRate = (g_sola.emaWallFrames > 1.0)
            ? (g_sola.emaIn / g_sola.emaWallFrames)
            : 1.0;
        const double backlogErr = (static_cast<double>(rawCount) - static_cast<double>(SolaAudioState::kTargetRaw)) / 8820.0;
        double targetRate = baseRate + backlogErr * 0.25;
        if (targetRate < 0.35) targetRate = 0.35;
        if (targetRate > 1.15) targetRate = 1.15;
        g_sola.rate = 0.90 * g_sola.rate + 0.10 * targetRate;
        g_sola.ratePct.store(static_cast<int>(g_sola.rate * 100.0 + 0.5), std::memory_order_relaxed);

        size_t wantedOut = static_cast<size_t>((wallUs * 44100LL + 500000LL) / 1000000LL);
        if (wantedOut > SolaAudioState::kMaxDrain) wantedOut = SolaAudioState::kMaxDrain;

        // Startup cushion: wait until ~30ms of raw audio is buffered before initial drain
        if (g_sola.totalSentFrames == 0 && rawCount < SolaAudioState::kWin + SolaAudioState::kSearch) {
            return;
        }

        auto ringAt = [&](size_t idx, size_t ch) -> int16_t {
            const size_t pos = (g_audioRing.tail + idx) % kAudioRingCapFrames;
            return g_audioRing.ring[pos * 2u + ch];
        };

        if (g_sola.rate >= 0.965 && g_sola.outFifo.empty()) {
            // Near 60 FPS: clean 1:1 bypass while keeping prevTail fresh for seamless transitions
            const size_t canTake = (rawCount > SolaAudioState::kOv)
                ? std::min(wantedOut, rawCount - SolaAudioState::kOv)
                : 0u;
            if (canTake > 0) {
                g_audioRing.drainScratch.resize(canTake * 2u);
                for (size_t i = 0; i < canTake; ++i) {
                    g_audioRing.drainScratch[i * 2u] = ringAt(i, 0);
                    g_audioRing.drainScratch[i * 2u + 1u] = ringAt(i, 1);
                }
                if (canTake >= SolaAudioState::kOv) {
                    const size_t tailBase = canTake - SolaAudioState::kOv;
                    for (size_t j = 0; j < SolaAudioState::kOv; ++j) {
                        g_sola.prevTail[j * 2u] = ringAt(tailBase + j, 0);
                        g_sola.prevTail[j * 2u + 1u] = ringAt(tailBase + j, 1);
                    }
                    g_sola.hasPrevTail = true;
                }
                g_audioRing.tail = (g_audioRing.tail + canTake) % kAudioRingCapFrames;
                g_audioRing.count -= canTake;
                g_sola.cursor = 0.0;
                toSend = canTake;
                g_sola.lastL = g_audioRing.drainScratch[(toSend - 1u) * 2u];
                g_sola.lastR = g_audioRing.drainScratch[(toSend - 1u) * 2u + 1u];
                g_sola.totalSentFrames += toSend;
                g_audioRing.queuedFrames.store(static_cast<uint32_t>(g_audioRing.count), std::memory_order_relaxed);
            }
        } else {
            // Phase-aligned SOLA time-stretch
            while ((g_sola.outFifo.size() / 2u) < wantedOut) {
                const size_t nom = static_cast<size_t>(std::max(0.0, g_sola.cursor) + 0.5);
                if (g_audioRing.count < nom + SolaAudioState::kWin) break;

                const size_t minStart = (nom > SolaAudioState::kSearch) ? (nom - SolaAudioState::kSearch) : 0u;
                const size_t maxStart = std::min(nom + SolaAudioState::kSearch, g_audioRing.count - SolaAudioState::kWin);
                size_t bestStart = nom;
                if (g_sola.hasPrevTail && minStart < maxStart) {
                    uint64_t bestSad = UINT64_MAX;
                    for (size_t s = minStart; s <= maxStart; s += 2u) {
                        uint64_t sad = 0;
                        for (size_t j = 0; j < SolaAudioState::kOv; j += 4u) {
                            const int a = (static_cast<int>(g_sola.prevTail[j * 2u]) +
                                           static_cast<int>(g_sola.prevTail[j * 2u + 1u])) >> 1;
                            const int b = (static_cast<int>(ringAt(s + j, 0)) +
                                           static_cast<int>(ringAt(s + j, 1))) >> 1;
                            const int d = a - b;
                            sad += static_cast<uint64_t>(d < 0 ? -d : d);
                            if (sad >= bestSad) break;
                        }
                        if (sad < bestSad) {
                            bestSad = sad;
                            bestStart = s;
                        }
                    }
                }

                if (g_sola.hasPrevTail) {
                    for (size_t j = 0; j < SolaAudioState::kOv; ++j) {
                        const int32_t wNew = static_cast<int32_t>(j);
                        const int32_t wOld = static_cast<int32_t>(SolaAudioState::kOv - j);
                        for (size_t ch = 0; ch < 2u; ++ch) {
                            const int32_t sOld = g_sola.prevTail[j * 2u + ch];
                            const int32_t sNew = ringAt(bestStart + j, ch);
                            const int16_t v = static_cast<int16_t>(
                                (sOld * wOld + sNew * wNew) / static_cast<int32_t>(SolaAudioState::kOv)
                            );
                            g_sola.outFifo.push_back(v);
                        }
                    }
                    for (size_t j = SolaAudioState::kOv; j < SolaAudioState::kHop; ++j) {
                        g_sola.outFifo.push_back(ringAt(bestStart + j, 0));
                        g_sola.outFifo.push_back(ringAt(bestStart + j, 1));
                    }
                } else {
                    for (size_t j = 0; j < SolaAudioState::kHop; ++j) {
                        g_sola.outFifo.push_back(ringAt(bestStart + j, 0));
                        g_sola.outFifo.push_back(ringAt(bestStart + j, 1));
                    }
                    g_sola.hasPrevTail = true;
                }

                for (size_t j = 0; j < SolaAudioState::kOv; ++j) {
                    g_sola.prevTail[j * 2u] = ringAt(bestStart + SolaAudioState::kHop + j, 0);
                    g_sola.prevTail[j * 2u + 1u] = ringAt(bestStart + SolaAudioState::kHop + j, 1);
                }

                g_sola.cursor += static_cast<double>(SolaAudioState::kHop) * g_sola.rate;
                if (g_sola.cursor > static_cast<double>(SolaAudioState::kSearch + 16u)) {
                    const size_t pop = std::min(
                        static_cast<size_t>(g_sola.cursor - static_cast<double>(SolaAudioState::kSearch)),
                        g_audioRing.count
                    );
                    g_audioRing.tail = (g_audioRing.tail + pop) % kAudioRingCapFrames;
                    g_audioRing.count -= pop;
                    g_sola.cursor -= static_cast<double>(pop);
                }
            }

            const size_t availOut = g_sola.outFifo.size() / 2u;
            const size_t takeOut = std::min(wantedOut, availOut);
            const size_t padFade = (takeOut < wantedOut && g_sola.totalSentFrames > 4410u)
                ? std::min<size_t>(wantedOut - takeOut, 192u)
                : 0u;
            toSend = takeOut + padFade;
            if (toSend > 0) {
                g_audioRing.drainScratch.resize(toSend * 2u);
                if (takeOut > 0) {
                    std::memcpy(g_audioRing.drainScratch.data(), g_sola.outFifo.data(), takeOut * 2u * sizeof(int16_t));
                    g_sola.outFifo.erase(g_sola.outFifo.begin(), g_sola.outFifo.begin() + static_cast<ptrdiff_t>(takeOut * 2u));
                    g_sola.lastL = g_audioRing.drainScratch[(takeOut - 1u) * 2u];
                    g_sola.lastR = g_audioRing.drainScratch[(takeOut - 1u) * 2u + 1u];
                }
                for (size_t i = 0; i < padFade; ++i) {
                    g_sola.lastL = static_cast<int16_t>((static_cast<int32_t>(g_sola.lastL) * 97) / 100);
                    g_sola.lastR = static_cast<int16_t>((static_cast<int32_t>(g_sola.lastR) * 97) / 100);
                    g_audioRing.drainScratch[(takeOut + i) * 2u] = g_sola.lastL;
                    g_audioRing.drainScratch[(takeOut + i) * 2u + 1u] = g_sola.lastR;
                }
                g_sola.totalSentFrames += toSend;
            }
            g_audioRing.queuedFrames.store(static_cast<uint32_t>(g_audioRing.count), std::memory_order_relaxed);
        }
    }

    if (toSend > 0) {
        sendBatch(g_audioRing.drainScratch.data(), toSend);
    }
}

void uninstall_audio_ring_hook() {
    if (!g_audioRing.hookActive.exchange(false, std::memory_order_acq_rel)) return;
    if (g_audioRing.writeSlot && g_audioRing.origWrite) {
        if (set_page_writable(g_audioRing.writeSlot, true)) {
            *g_audioRing.writeSlot = g_audioRing.origWrite;
            if (g_audioRing.resetSlot && g_audioRing.origReset) {
                *g_audioRing.resetSlot = g_audioRing.origReset;
            }
            set_page_writable(g_audioRing.writeSlot, false);
        }
    }
    g_audioRing.writeSlot = nullptr;
    g_audioRing.origWrite = nullptr;
    g_audioRing.resetSlot = nullptr;
    g_audioRing.origReset = nullptr;
    clear_audio_ring();
}

void bind_play_asset_manager(void* coreHandle) {
    if (!coreHandle) return;
    JavaVM* vm = g_androidJavaVm.load(std::memory_order_acquire);
    if (vm) {
        using SetJavaVmFn = void (*)(JavaVM*);
        auto setVm = reinterpret_cast<SetJavaVmFn>(dlsym(coreHandle, "_ZN9Framework7CJavaVM9SetJavaVMEP7_JavaVM"));
        if (setVm) setVm(vm);
    }
    AAssetManager* mgr = g_androidAssetManager.load(std::memory_order_acquire);
    if (!mgr) return;

    auto instPtr = reinterpret_cast<void**>(
        dlsym(coreHandle, "_ZN10CSingletonIN9Framework7Android13CAssetManagerEE10m_instanceE")
    );
    using SetAssetMgrFn = void (*)(void*, AAssetManager*);
    auto setMgr = reinterpret_cast<SetAssetMgrFn>(
        dlsym(coreHandle, "_ZN9Framework7Android13CAssetManager15SetAssetManagerEP13AAssetManager")
    );
    if (!instPtr || !setMgr) return;

    if (*instPtr == nullptr) {
        using AssetStreamCtorFn = void (*)(void*, const char*);
        using AssetStreamDtorFn = void (*)(void*);
        auto ctor = reinterpret_cast<AssetStreamCtorFn>(dlsym(coreHandle, "_ZN9Framework7Android12CAssetStreamC1EPKc"));
        auto dtor = reinterpret_cast<AssetStreamDtorFn>(dlsym(coreHandle, "_ZN9Framework7Android12CAssetStreamD1Ev"));
        if (ctor) {
            std::vector<uint8_t> probeMem(512, 0);
            try {
                ctor(probeMem.data(), "__igruxa_asset_probe__");
                if (dtor) dtor(probeMem.data());
            } catch (...) {
                // CAssetManager singleton is now safely initialized via Play!'s call_once
            }
        }
    }
    if (*instPtr != nullptr) {
        setMgr(*instPtr, mgr);
        g_perf.gameConfigBound.store(true, std::memory_order_release);
        LOGI("Bound Play! AAssetManager for GameConfig.xml");
    }
}

void perf_on_video_presented(bool isHw) {
    if (isHw) g_perf.hwGlesActive.store(true, std::memory_order_relaxed);
    g_perf.windowFrames++;
}

int64_t thread_cpu_now_ns() {
    struct timespec ts{};
    if (clock_gettime(CLOCK_THREAD_CPUTIME_ID, &ts) != 0) return 0;
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
}

void perf_record_run_sample(int64_t totalRunUs, int64_t glUs, int64_t cpuRunUs, int64_t preCbUs) {
    const int64_t emuUs = (totalRunUs > glUs) ? (totalRunUs - glUs) : 0;
    g_perf.emuSumUs += emuUs;
    g_perf.glSumUs += glUs;
    g_perf.cpuSumUs += (cpuRunUs > 0) ? cpuRunUs : 0;
    if (preCbUs >= 0) g_perf.preCbSumUs += preCbUs;
    if (emuUs > g_perf.emuMaxWindowUs) g_perf.emuMaxWindowUs = emuUs;
    g_perf.runSamples++;

    const int64_t nowNs = std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
    if (g_perf.windowStartNs == 0) {
        g_perf.windowStartNs = nowNs;
        return;
    }
    const int64_t elapsedNs = nowNs - g_perf.windowStartNs;
    if (elapsedNs >= 500000000LL) {
        const double sec = static_cast<double>(elapsedNs) / 1e9;
        const int64_t fps10 = static_cast<int64_t>((static_cast<double>(g_perf.windowFrames) * 10.0) / sec + 0.5);
        const int64_t run10 = static_cast<int64_t>((static_cast<double>(g_perf.runSamples) * 10.0) / sec + 0.5);
        g_perf.fpsX10.store(fps10, std::memory_order_relaxed);
        g_perf.runHzX10.store(run10, std::memory_order_relaxed);
        if (g_perf.runSamples > 0) {
            const int64_t n = static_cast<int64_t>(g_perf.runSamples);
            g_perf.emuAvgUs.store(g_perf.emuSumUs / n, std::memory_order_relaxed);
            g_perf.glAvgUs.store(g_perf.glSumUs / n, std::memory_order_relaxed);
            g_perf.cpuAvgUs.store(g_perf.cpuSumUs / n, std::memory_order_relaxed);
            g_perf.preCbAvgUs.store(g_perf.preCbSumUs / n, std::memory_order_relaxed);
            g_perf.emuMaxUs.store(g_perf.emuMaxWindowUs, std::memory_order_relaxed);
            ps2_tuner_on_window(fps10, g_perf.emuSumUs / n, g_perf.cpuSumUs / n);
        } else {
            ps2_tuner_on_window(fps10, 0, 0);
        }
        g_perf.windowFrames = 0;
        g_perf.emuSumUs = 0;
        g_perf.glSumUs = 0;
        g_perf.cpuSumUs = 0;
        g_perf.preCbSumUs = 0;
        g_perf.emuMaxWindowUs = 0;
        g_perf.runSamples = 0;
        g_perf.windowStartNs = nowNs;
    }
}

std::string sample_threads_and_clocks() {
    std::lock_guard<std::mutex> lk(g_perf.procMutex);
    const int64_t nowNs = std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
    const double elapsedSec = (g_perf.prevProcSampleNs > 0 && nowNs > g_perf.prevProcSampleNs)
        ? static_cast<double>(nowNs - g_perf.prevProcSampleNs) / 1e9
        : 0.0;
    const long clkTck = sysconf(_SC_CLK_TCK);

    struct ThreadInfo {
        std::string name;
        int pct;
        int core;
    };
    std::vector<ThreadInfo> active;
    std::unordered_map<int, uint64_t> nextTicks;

    DIR* dir = opendir("/proc/self/task");
    if (dir) {
        struct dirent* ent = nullptr;
        while ((ent = readdir(dir)) != nullptr) {
            if (!std::isdigit(static_cast<unsigned char>(ent->d_name[0]))) continue;
            const int tid = std::atoi(ent->d_name);
            char path[128];
            std::snprintf(path, sizeof(path), "/proc/self/task/%d/stat", tid);
            FILE* f = std::fopen(path, "r");
            if (!f) continue;
            char line[512];
            const char* ok = std::fgets(line, sizeof(line), f);
            std::fclose(f);
            if (!ok) continue;

            const char* lparen = std::strchr(line, '(');
            const char* rparen = std::strrchr(line, ')');
            if (!lparen || !rparen || rparen <= lparen + 1) continue;
            std::string comm(lparen + 1, static_cast<size_t>(rparen - lparen - 1));
            const char* p = rparen + 1;
            while (*p == ' ') ++p;

            std::vector<const char*> toks;
            char* writable = const_cast<char*>(p);
            char* cur = writable;
            while (*cur) {
                while (*cur == ' ') ++cur;
                if (!*cur) break;
                toks.push_back(cur);
                while (*cur && *cur != ' ') ++cur;
                if (*cur == ' ') { *cur = '\0'; ++cur; }
            }
            if (toks.size() < 37) continue;
            const uint64_t utime = std::strtoull(toks[11], nullptr, 10);
            const uint64_t stime = std::strtoull(toks[12], nullptr, 10);
            const int core = std::atoi(toks[36]);
            const uint64_t totalTicks = utime + stime;
            nextTicks[tid] = totalTicks;

            int pct = 0;
            auto it = g_perf.prevThreadTicks.find(tid);
            if (it != g_perf.prevThreadTicks.end() && elapsedSec > 0.05 && clkTck > 0 && totalTicks >= it->second) {
                const double dSec = static_cast<double>(totalTicks - it->second) / static_cast<double>(clkTck);
                pct = static_cast<int>((dSec * 100.0) / elapsedSec + 0.5);
            }
            if (pct >= 2) {
                active.push_back({comm, pct, core});
            }
        }
        closedir(dir);
    }
    g_perf.prevThreadTicks.swap(nextTicks);
    g_perf.prevProcSampleNs = nowNs;

    std::sort(active.begin(), active.end(), [](const ThreadInfo& a, const ThreadInfo& b) {
        return a.pct > b.pct;
    });

    std::string out;
    char tmp[128];
    const size_t lim = std::min<size_t>(active.size(), 4);
    for (size_t i = 0; i < lim; ++i) {
        if (i > 0) out += " | ";
        std::snprintf(tmp, sizeof(tmp), "%s:%d%%@c%d", active[i].name.c_str(), active[i].pct, active[i].core);
        out += tmp;
    }

    auto readIntFile = [](const char* p) -> long {
        FILE* fp = std::fopen(p, "r");
        if (!fp) return -1;
        long val = -1;
        if (std::fscanf(fp, "%ld", &val) != 1) val = -1;
        std::fclose(fp);
        return val;
    };
    const long f0 = readIntFile("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq");
    const long f6 = readIntFile("/sys/devices/system/cpu/cpu6/cpufreq/scaling_cur_freq");
    if (f0 > 0 || f6 > 0) {
        std::snprintf(tmp, sizeof(tmp), " | clk:%ld/%ldMHz", f0 > 0 ? f0 / 1000 : 0L, f6 > 0 ? f6 / 1000 : 0L);
        out += tmp;
    }
    return out;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    g_androidJavaVm.store(vm, std::memory_order_release);
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeSetAssetManager(
    JNIEnv* env, jclass /*clazz*/, jobject assetManager
) {
    if (!env) return;
    if (g_assetManagerGlobalRef != nullptr) {
        env->DeleteGlobalRef(g_assetManagerGlobalRef);
        g_assetManagerGlobalRef = nullptr;
    }
    if (assetManager != nullptr) {
        g_assetManagerGlobalRef = env->NewGlobalRef(assetManager);
        AAssetManager* mgr = AAssetManager_fromJava(env, g_assetManagerGlobalRef);
        g_androidAssetManager.store(mgr, std::memory_order_release);
    } else {
        g_androidAssetManager.store(nullptr, std::memory_order_release);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeResetPerfStats(
    JNIEnv* /*env*/, jclass /*clazz*/
) {
    reset_perf_monitor();
    clear_last_error();
    g_audioRing.drops.store(0, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeSetPs2PerfMode(
    JNIEnv* /*env*/, jclass /*clazz*/, jint mode
) {
    const int clamped = (mode < 0) ? 0 : ((mode > 2) ? 2 : static_cast<int>(mode));
    g_ps2Tune.mode.store(clamped, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lk(g_ps2Tune.vmMutex);
    g_ps2Tune.lowFpsStreak = 0;
    g_ps2Tune.highFpsStreak = 0;
    g_ps2Tune.gsSlowStreak = 0;
    g_ps2Tune.gsFastStreak = 0;
    if (clamped == 0) {
        if (g_ps2Tune.eeLevel != 0) ps2_tuner_apply_ee_level_locked(0);
        g_ps2Tune.gsSkipMode = 0;
        g_ps2Tune.gsDrawPct.store(100, std::memory_order_relaxed);
        if (g_ps2Tune.vm && g_ps2Tune.getGsHandler && g_ps2Tune.setDrawEnabled) {
            if (void* gs = g_ps2Tune.getGsHandler(g_ps2Tune.vm)) {
                g_ps2Tune.setDrawEnabled(gs, true);
                g_ps2Tune.lastDrawSent = 1;
            }
        }
    }
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeGetPerfStats(
    JNIEnv* env, jclass /*clazz*/
) {
    jlong values[13];
    values[0] = static_cast<jlong>(g_perf.fpsX10.load(std::memory_order_relaxed));
    values[1] = static_cast<jlong>(g_perf.emuAvgUs.load(std::memory_order_relaxed));
    values[2] = static_cast<jlong>(g_perf.emuMaxUs.load(std::memory_order_relaxed));
    values[3] = static_cast<jlong>(g_perf.glAvgUs.load(std::memory_order_relaxed));
    const uint32_t qFrames = g_audioRing.queuedFrames.load(std::memory_order_relaxed);
    values[4] = static_cast<jlong>((static_cast<uint64_t>(qFrames) * 1000ULL) / 44100ULL);
    values[5] = static_cast<jlong>(g_audioRing.drops.load(std::memory_order_relaxed));
    jlong flags = 0;
    if (g_audioRing.hookActive.load(std::memory_order_relaxed)) flags |= 1;
    if (g_perf.gameConfigBound.load(std::memory_order_relaxed)) flags |= 2;
    if (g_perf.hwGlesActive.load(std::memory_order_relaxed)) flags |= 4;
    values[6] = flags;
    values[7] = static_cast<jlong>(g_perf.cpuAvgUs.load(std::memory_order_relaxed));
    values[8] = static_cast<jlong>(g_perf.preCbAvgUs.load(std::memory_order_relaxed));
    values[9] = static_cast<jlong>(g_perf.runHzX10.load(std::memory_order_relaxed));
    values[10] = static_cast<jlong>(g_ps2Tune.eePct.load(std::memory_order_relaxed));
    values[11] = static_cast<jlong>(g_ps2Tune.gsDrawPct.load(std::memory_order_relaxed));
    values[12] = static_cast<jlong>(g_ps2Tune.mode.load(std::memory_order_relaxed));
    jlongArray out = env->NewLongArray(13);
    if (out) env->SetLongArrayRegion(out, 0, 13, values);
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeGetDebugSnapshot(
    JNIEnv* env, jclass /*clazz*/
) {
    const double fps = static_cast<double>(g_perf.fpsX10.load(std::memory_order_relaxed)) / 10.0;
    const double runHz = static_cast<double>(g_perf.runHzX10.load(std::memory_order_relaxed)) / 10.0;
    const double wallMs = static_cast<double>(g_perf.emuAvgUs.load(std::memory_order_relaxed)) / 1000.0;
    const double maxMs = static_cast<double>(g_perf.emuMaxUs.load(std::memory_order_relaxed)) / 1000.0;
    const double cpuMs = static_cast<double>(g_perf.cpuAvgUs.load(std::memory_order_relaxed)) / 1000.0;
    const double preMs = static_cast<double>(g_perf.preCbAvgUs.load(std::memory_order_relaxed)) / 1000.0;
    const double glMs = static_cast<double>(g_perf.glAvgUs.load(std::memory_order_relaxed)) / 1000.0;
    const double waitMs = (wallMs > cpuMs) ? (wallMs - cpuMs) : 0.0;
    const uint64_t audMs = (static_cast<uint64_t>(g_audioRing.queuedFrames.load(std::memory_order_relaxed)) * 1000ULL) / 44100ULL;
    const unsigned long long drops = static_cast<unsigned long long>(g_audioRing.drops.load(std::memory_order_relaxed));
    const int eePct = g_ps2Tune.eePct.load(std::memory_order_relaxed);
    const int gsPct = g_ps2Tune.gsDrawPct.load(std::memory_order_relaxed);
    const int solaPct = g_sola.ratePct.load(std::memory_order_relaxed);
    const int pinned = g_cpuAff.active.load(std::memory_order_relaxed) ? 1 : 0;
    const std::string th = sample_threads_and_clocks();
    char line[768];
    std::snprintf(
        line, sizeof(line),
        "fps=%.1f run=%.1f wall=%.1f(max=%.1f) cpu=%.1f wait=%.1f pre=%.1f gl=%.1f ee=%d%% gs=%d%% sola=%d%% pin=%d aud=%llums drops=%llu gc=%d%s%s",
        fps, runHz, wallMs, maxMs, cpuMs, waitMs, preMs, glMs,
        eePct, gsPct, solaPct, pinned,
        static_cast<unsigned long long>(audMs), drops,
        g_perf.gameConfigBound.load(std::memory_order_relaxed) ? 1 : 0,
        th.empty() ? "" : " | ", th.c_str()
    );
    return env->NewStringUTF(line);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeGetRendererName(
    JNIEnv* env, jclass /*clazz*/
) {
    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
    return env->NewStringUTF(g_perf.rendererName.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeGetLastError(
    JNIEnv* env, jclass /*clazz*/
) {
    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
    return env->NewStringUTF(g_perf.lastError.c_str());
}
#else
#define LOGI(...) do {} while (0)
#define LOGE(...) do {} while (0)
#endif

// ============================================================================
// Minimal self-contained Libretro ABI definitions (RETRO_API_VERSION == 1)
// ============================================================================
extern "C" {

#define RETRO_API_VERSION 1

enum retro_pixel_format {
    RETRO_PIXEL_FORMAT_0RGB1555 = 0,
    RETRO_PIXEL_FORMAT_XRGB8888 = 1,
    RETRO_PIXEL_FORMAT_RGB565   = 2
};

enum {
    RETRO_ENVIRONMENT_SET_ROTATION       = 1,
    RETRO_ENVIRONMENT_GET_OVERSCAN       = 2,
    RETRO_ENVIRONMENT_GET_CAN_DUPE       = 3,
    RETRO_ENVIRONMENT_SET_MESSAGE        = 6,
    RETRO_ENVIRONMENT_SHUTDOWN           = 7,
    RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL = 8,
    RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY = 9,
    RETRO_ENVIRONMENT_SET_PIXEL_FORMAT   = 10,
    RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS = 11,
    RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK = 12,
    RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE = 13,
    RETRO_ENVIRONMENT_SET_HW_RENDER      = 14,
    RETRO_ENVIRONMENT_GET_VARIABLE       = 15,
    RETRO_ENVIRONMENT_SET_VARIABLES      = 16,
    RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE = 17,
    RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME = 18,
    RETRO_ENVIRONMENT_GET_LIBRETRO_PATH  = 19,
    RETRO_ENVIRONMENT_SET_FRAME_TIME_CALLBACK = 21,
    RETRO_ENVIRONMENT_SET_AUDIO_CALLBACK = 22,
    RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE = 23,
    RETRO_ENVIRONMENT_GET_INPUT_DEVICE_CAPABILITIES = 24,
    RETRO_ENVIRONMENT_GET_LOG_INTERFACE  = 27,
    RETRO_ENVIRONMENT_GET_PERF_INTERFACE = 28,
    RETRO_ENVIRONMENT_GET_CORE_ASSETS_DIRECTORY = 30,
    RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY = 31,
    RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO = 32,
    RETRO_ENVIRONMENT_SET_PROC_ADDRESS_CALLBACK = 33,
    RETRO_ENVIRONMENT_SET_SUBSYSTEM_INFO = 34,
    RETRO_ENVIRONMENT_SET_CONTROLLER_INFO = 35,
    RETRO_ENVIRONMENT_SET_MEMORY_MAPS    = 36,
    RETRO_ENVIRONMENT_SET_GEOMETRY       = 37,
    RETRO_ENVIRONMENT_GET_USERNAME       = 38,
    RETRO_ENVIRONMENT_GET_LANGUAGE       = 39,
    RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER = 40,
    RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE = 41,
    RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS = 42,
    RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE = 43,
    RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER = 44
};

#ifndef RETRO_HW_FRAME_BUFFER_VALID
#define RETRO_HW_FRAME_BUFFER_VALID ((void*)-1)
#endif

typedef void (*retro_hw_context_reset_t)(void);
typedef uintptr_t (*retro_hw_get_current_framebuffer_t)(void);
typedef void (*retro_proc_address_t)(void);
typedef retro_proc_address_t (*retro_hw_get_proc_address_t)(const char *sym);

struct retro_hw_render_callback {
    unsigned context_type;
    retro_hw_context_reset_t context_reset;
    retro_hw_get_current_framebuffer_t get_current_framebuffer;
    retro_hw_get_proc_address_t get_proc_address;
    bool depth;
    bool stencil;
    bool bottom_left_origin;
    unsigned version_major;
    unsigned version_minor;
    bool cache_context;
    retro_hw_context_reset_t context_destroy;
    bool debug_context;
};

struct retro_system_info {
    const char *library_name;
    const char *library_version;
    const char *valid_extensions;
    bool        need_fullpath;
    bool        block_extract;
};

struct retro_game_geometry {
    unsigned base_width;
    unsigned base_height;
    unsigned max_width;
    unsigned max_height;
    float    aspect_ratio;
};

struct retro_system_timing {
    double fps;
    double sample_rate;
};

struct retro_system_av_info {
    struct retro_game_geometry geometry;
    struct retro_system_timing timing;
};

struct retro_variable {
    const char *key;
    const char *value;
};

struct retro_game_info {
    const char *path;
    const void *data;
    size_t      size;
    const char *meta;
};

typedef bool (*retro_environment_t)(unsigned cmd, void *data);
typedef void (*retro_video_refresh_t)(const void *data, unsigned width, unsigned height, size_t pitch);
typedef void (*retro_audio_sample_t)(int16_t left, int16_t right);
typedef size_t (*retro_audio_sample_batch_t)(const int16_t *data, size_t frames);
typedef void (*retro_input_poll_t)(void);
typedef int16_t (*retro_input_state_t)(unsigned port, unsigned device, unsigned index, unsigned id);

} // extern "C"

namespace {

// ============================================================================
// Pure-Register Perceptual Color Distance (Zero LUT -> Zero L1 Cache Misses)
// ============================================================================
inline uint16_t conv_1555_to_565(uint16_t p) {
    return static_cast<uint16_t>(((p & 0x7C00u) << 1) | ((p & 0x03E0u) << 1) | ((p & 0x0200u) >> 4) | (p & 0x001Fu));
}

inline uint16_t mix50_565(uint16_t a, uint16_t b) {
    return static_cast<uint16_t>((a & b) + (((a ^ b) & 0xF7DEu) >> 1));
}

inline uint16_t mix25_565(uint16_t a, uint16_t b) {
    return mix50_565(a, mix50_565(a, b));
}

inline uint16_t mix75_565(uint16_t a, uint16_t b) {
    return mix50_565(b, mix50_565(a, b));
}

// Fast register-only BT.601 luma + chroma weighted distance (scale ~0..14900, threshold 1200)
inline int df565(uint16_t a, uint16_t b) {
    if (a == b) return 0;
    int dr = static_cast<int>((a & 0xF800u) >> 8) - static_cast<int>((b & 0xF800u) >> 8);
    int dg = static_cast<int>((a & 0x07E0u) >> 3) - static_cast<int>((b & 0x07E0u) >> 3);
    int db = static_cast<int>((a & 0x001Fu) << 3) - static_cast<int>((b & 0x001Fu) << 3);
    int dy = (dr * 19 + dg * 38 + db * 7) >> 6;
    if (dy < 0) dy = -dy;
    if (dr < 0) dr = -dr;
    if (dg < 0) dg = -dg;
    if (db < 0) db = -db;
    return dy * 48 + ((dr + dg + db) << 2);
}

inline bool eq565(uint16_t a, uint16_t b) {
    return df565(a, b) < 1200;
}

// --- XRGB8888 helpers ---
inline uint32_t mix50_888(uint32_t a, uint32_t b) {
    return (a & b) + (((a ^ b) & 0xFEFEFEFEu) >> 1);
}

inline uint32_t mix25_888(uint32_t a, uint32_t b) {
    return mix50_888(a, mix50_888(a, b));
}

inline uint32_t mix75_888(uint32_t a, uint32_t b) {
    return mix50_888(b, mix50_888(a, b));
}

inline int df888(uint32_t a, uint32_t b) {
    if (a == b) return 0;
    int dr = static_cast<int>((a >> 16) & 0xFF) - static_cast<int>((b >> 16) & 0xFF);
    int dg = static_cast<int>((a >> 8)  & 0xFF) - static_cast<int>((b >> 8)  & 0xFF);
    int db = static_cast<int>(a & 0xFF)         - static_cast<int>(b & 0xFF);
    int dy = (dr * 19 + dg * 38 + db * 7) >> 6;
    if (dy < 0) dy = -dy;
    if (dr < 0) dr = -dr;
    if (dg < 0) dg = -dg;
    if (db < 0) db = -db;
    return dy * 48 + ((dr + dg + db) << 2);
}

inline bool eq888(uint32_t a, uint32_t b) {
    return df888(a, b) < 1200;
}

// ============================================================================
// Templated 2xBR and 3xBR Corner Rules (RGB565 & XRGB8888)
// ============================================================================
template <typename Px, typename DistFn, typename EqFn, typename Mix25Fn, typename Mix50Fn, typename Mix75Fn>
inline void xbr2_corner(
    Px& nUp, Px& nLeft, Px& nCorner,
    Px pe, Px pi, Px ph, Px pf,
    Px pg, Px pc, Px pd, Px pb,
    Px pi5, Px ph5, Px pi4, Px pf4,
    DistFn df, EqFn eq, Mix25Fn /*m25*/, Mix50Fn m50, Mix75Fn m75
) {
    if (pe == pf || pe == ph) return;
    int e = df(pe, pc) + df(pe, pg) + df(pi, ph5) + df(pi, pf4) + 4 * df(ph, pf);
    int i = df(ph, pd) + df(pf, pb) + df(pe, pi5) + df(pe, pi4) + 4 * df(pe, pi);
    if (e >= i) return;

    bool ex = (!eq(pf, pb) && !eq(pf, pc))
           || (!eq(ph, pd) && !eq(ph, pg))
           || (eq(pe, pi) && ((!eq(pf, pf4) && !eq(pf, pi4)) || (!eq(ph, ph5) && !eq(ph, pi5))))
           || eq(pe, pg) || eq(pe, pc);
    if (!ex) return;

    Px px = (df(pe, pf) <= df(pe, ph)) ? pf : ph;
    int ke = df(pf, pg);
    int ki = df(ph, pc);
    bool left = (ke * 2 <= ki) && (pe != pg) && (pd != pg);
    bool up   = (ke >= ki * 2) && (pe != pc) && (pb != pc);

    if (left && up) {
        nLeft = m75(nLeft, px);
        nUp = m75(nUp, px);
        nCorner = px;
    } else if (left) {
        nLeft = m75(nLeft, px);
        nCorner = px;
    } else if (up) {
        nUp = m75(nUp, px);
        nCorner = px;
    } else {
        nCorner = m50(nCorner, px);
    }
}

template <typename Px, typename DistFn, typename EqFn, typename Mix25Fn, typename Mix50Fn, typename Mix75Fn>
inline void xbr3_corner(
    Px& n2, Px& n5, Px& n6, Px& n7, Px& n8,
    Px pe, Px pi, Px ph, Px pf,
    Px pg, Px pc, Px pd, Px pb,
    Px pi5, Px ph5, Px pi4, Px pf4,
    DistFn df, EqFn eq, Mix25Fn m25, Mix50Fn m50, Mix75Fn m75
) {
    if (pe == pf || pe == ph) return;
    int e = df(pe, pc) + df(pe, pg) + df(pi, ph5) + df(pi, pf4) + 4 * df(ph, pf);
    int i = df(ph, pd) + df(pf, pb) + df(pe, pi5) + df(pe, pi4) + 4 * df(pe, pi);
    if (e >= i) return;

    bool ex = (!eq(pf, pb) && !eq(pf, pc))
           || (!eq(ph, pd) && !eq(ph, pg))
           || (eq(pe, pi) && ((!eq(pf, pf4) && !eq(pf, pi4)) || (!eq(ph, ph5) && !eq(ph, pi5))))
           || eq(pe, pg) || eq(pe, pc);
    if (!ex) return;

    Px px = (df(pe, pf) <= df(pe, ph)) ? pf : ph;
    int ke = df(pf, pg);
    int ki = df(ph, pc);
    bool left = (ke * 2 <= ki) && (pe != pg) && (pd != pg);
    bool up   = (ke >= ki * 2) && (pe != pc) && (pb != pc);

    if (left && up) {
        n7 = m75(n7, px);
        n6 = m25(n6, px);
        n5 = n7;
        n2 = n6;
        n8 = px;
    } else if (left) {
        n7 = m75(n7, px);
        n5 = m25(n5, px);
        n6 = m25(n6, px);
        n8 = px;
    } else if (up) {
        n5 = m75(n5, px);
        n7 = m25(n7, px);
        n2 = m25(n2, px);
        n8 = px;
    } else {
        n8 = m50(n8, px);
    }
}

// ============================================================================
// Direct-Read Strip Upscalers (Zero Full-Frame Padding Copy!)
// ============================================================================
template <typename Px, typename DistFn, typename EqFn, typename Mix25Fn, typename Mix50Fn, typename Mix75Fn>
void upscale_2x_strip(
    const uint8_t* srcBytes, size_t srcPitch,
    Px* dst, int dstStride,
    int w, int h, int yStart, int yEnd,
    DistFn df, EqFn eq, Mix25Fn m25, Mix50Fn m50, Mix75Fn m75
) {
    for (int y = yStart; y < yEnd; ++y) {
        const Px* rM2 = reinterpret_cast<const Px*>(srcBytes + std::max(0, y - 2) * srcPitch);
        const Px* rM1 = reinterpret_cast<const Px*>(srcBytes + std::max(0, y - 1) * srcPitch);
        const Px* r0  = reinterpret_cast<const Px*>(srcBytes + y * srcPitch);
        const Px* rP1 = reinterpret_cast<const Px*>(srcBytes + std::min(h - 1, y + 1) * srcPitch);
        const Px* rP2 = reinterpret_cast<const Px*>(srcBytes + std::min(h - 1, y + 2) * srcPitch);

        Px* out0 = dst + (y * 2 + 0) * dstStride;
        Px* out1 = dst + (y * 2 + 1) * dstStride;

        auto process_x = [&](int x, int xm2, int xm1, int xp1, int xp2) {
            Px E = r0[x];
            Px B = rM1[x];
            Px D = r0[xm1];
            Px F = r0[xp1];
            Px H = rP1[x];
            int ox = x * 2;

            // Fast skip on flat regions AND straight horizontal/vertical edges!
            if ((E == D && E == F) || (E == B && E == H)) {
                out0[ox] = E; out0[ox + 1] = E;
                out1[ox] = E; out1[ox + 1] = E;
                return;
            }

            Px A1 = rM2[xm1], B1 = rM2[x], C1 = rM2[xp1];
            Px A0 = rM1[xm2], A  = rM1[xm1], C = rM1[xp1], C4 = rM1[xp2];
            Px D0 = r0[xm2],  F4 = r0[xp2];
            Px G0 = rP1[xm2], G  = rP1[xm1], I = rP1[xp1], I4 = rP1[xp2];
            Px G5 = rP2[xm1], H5 = rP2[x],   I5 = rP2[xp1];

            Px e0 = E, e1 = E, e2 = E, e3 = E;

            xbr2_corner(e1, e2, e3, E, I, H, F, G, C, D, B, I5, H5, I4, F4, df, eq, m25, m50, m75);
            xbr2_corner(e3, e0, e2, E, G, D, H, A, I, B, F, G0, D0, G5, H5, df, eq, m25, m50, m75);
            xbr2_corner(e2, e1, e0, E, A, B, D, C, G, F, H, A1, B1, A0, D0, df, eq, m25, m50, m75);
            xbr2_corner(e0, e3, e1, E, C, F, B, I, A, H, D, C4, F4, C1, B1, df, eq, m25, m50, m75);

            out0[ox] = e0; out0[ox + 1] = e1;
            out1[ox] = e2; out1[ox + 1] = e3;
        };

        if (w >= 4) {
            process_x(0, 0, 0, 1, 2);
            process_x(1, 0, 0, 2, 3);
            for (int x = 2; x < w - 2; ++x) {
                Px E = r0[x];
                Px B = rM1[x];
                Px D = r0[x - 1];
                Px F = r0[x + 1];
                Px H = rP1[x];
                int ox = x * 2;
                if ((E == D && E == F) || (E == B && E == H)) {
                    out0[ox] = E; out0[ox + 1] = E;
                    out1[ox] = E; out1[ox + 1] = E;
                    continue;
                }
                Px A1 = rM2[x - 1], B1 = rM2[x], C1 = rM2[x + 1];
                Px A0 = rM1[x - 2], A  = rM1[x - 1], C = rM1[x + 1], C4 = rM1[x + 2];
                Px D0 = r0[x - 2],  F4 = r0[x + 2];
                Px G0 = rP1[x - 2], G  = rP1[x - 1], I = rP1[x + 1], I4 = rP1[x + 2];
                Px G5 = rP2[x - 1], H5 = rP2[x],     I5 = rP2[x + 1];

                Px e0 = E, e1 = E, e2 = E, e3 = E;
                xbr2_corner(e1, e2, e3, E, I, H, F, G, C, D, B, I5, H5, I4, F4, df, eq, m25, m50, m75);
                xbr2_corner(e3, e0, e2, E, G, D, H, A, I, B, F, G0, D0, G5, H5, df, eq, m25, m50, m75);
                xbr2_corner(e2, e1, e0, E, A, B, D, C, G, F, H, A1, B1, A0, D0, df, eq, m25, m50, m75);
                xbr2_corner(e0, e3, e1, E, C, F, B, I, A, H, D, C4, F4, C1, B1, df, eq, m25, m50, m75);

                out0[ox] = e0; out0[ox + 1] = e1;
                out1[ox] = e2; out1[ox + 1] = e3;
            }
            process_x(w - 2, w - 4, w - 3, w - 1, w - 1);
            process_x(w - 1, w - 3, w - 2, w - 1, w - 1);
        } else {
            for (int x = 0; x < w; ++x) {
                process_x(x, std::max(0, x - 2), std::max(0, x - 1), std::min(w - 1, x + 1), std::min(w - 1, x + 2));
            }
        }
    }
}

template <typename Px, typename DistFn, typename EqFn, typename Mix25Fn, typename Mix50Fn, typename Mix75Fn>
void upscale_3x_strip(
    const uint8_t* srcBytes, size_t srcPitch,
    Px* dst, int dstStride,
    int w, int h, int yStart, int yEnd,
    DistFn df, EqFn eq, Mix25Fn m25, Mix50Fn m50, Mix75Fn m75
) {
    for (int y = yStart; y < yEnd; ++y) {
        const Px* rM2 = reinterpret_cast<const Px*>(srcBytes + std::max(0, y - 2) * srcPitch);
        const Px* rM1 = reinterpret_cast<const Px*>(srcBytes + std::max(0, y - 1) * srcPitch);
        const Px* r0  = reinterpret_cast<const Px*>(srcBytes + y * srcPitch);
        const Px* rP1 = reinterpret_cast<const Px*>(srcBytes + std::min(h - 1, y + 1) * srcPitch);
        const Px* rP2 = reinterpret_cast<const Px*>(srcBytes + std::min(h - 1, y + 2) * srcPitch);

        Px* out0 = dst + (y * 3 + 0) * dstStride;
        Px* out1 = dst + (y * 3 + 1) * dstStride;
        Px* out2 = dst + (y * 3 + 2) * dstStride;

        auto process_x = [&](int x, int xm2, int xm1, int xp1, int xp2) {
            Px E = r0[x];
            Px B = rM1[x];
            Px D = r0[xm1];
            Px F = r0[xp1];
            Px H = rP1[x];
            int ox = x * 3;

            if ((E == D && E == F) || (E == B && E == H)) {
                out0[ox] = E; out0[ox + 1] = E; out0[ox + 2] = E;
                out1[ox] = E; out1[ox + 1] = E; out1[ox + 2] = E;
                out2[ox] = E; out2[ox + 1] = E; out2[ox + 2] = E;
                return;
            }

            Px A1 = rM2[xm1], B1 = rM2[x], C1 = rM2[xp1];
            Px A0 = rM1[xm2], A  = rM1[xm1], C = rM1[xp1], C4 = rM1[xp2];
            Px D0 = r0[xm2],  F4 = r0[xp2];
            Px G0 = rP1[xm2], G  = rP1[xm1], I = rP1[xp1], I4 = rP1[xp2];
            Px G5 = rP2[xm1], H5 = rP2[x],   I5 = rP2[xp1];

            Px e0 = E, e1 = E, e2 = E;
            Px e3 = E, e4 = E, e5 = E;
            Px e6 = E, e7 = E, e8 = E;

            xbr3_corner(e2, e5, e6, e7, e8, E, I, H, F, G, C, D, B, I5, H5, I4, F4, df, eq, m25, m50, m75);
            xbr3_corner(e0, e3, e8, e7, e6, E, G, D, H, A, I, B, F, G0, D0, G5, H5, df, eq, m25, m50, m75);
            xbr3_corner(e6, e3, e2, e1, e0, E, A, B, D, C, G, F, H, A1, B1, A0, D0, df, eq, m25, m50, m75);
            xbr3_corner(e8, e5, e0, e1, e2, E, C, F, B, I, A, H, D, C4, F4, C1, B1, df, eq, m25, m50, m75);

            out0[ox] = e0; out0[ox + 1] = e1; out0[ox + 2] = e2;
            out1[ox] = e3; out1[ox + 1] = e4; out1[ox + 2] = e5;
            out2[ox] = e6; out2[ox + 1] = e7; out2[ox + 2] = e8;
        };

        if (w >= 4) {
            process_x(0, 0, 0, 1, 2);
            process_x(1, 0, 0, 2, 3);
            for (int x = 2; x < w - 2; ++x) {
                Px E = r0[x];
                Px B = rM1[x];
                Px D = r0[x - 1];
                Px F = r0[x + 1];
                Px H = rP1[x];
                int ox = x * 3;
                if ((E == D && E == F) || (E == B && E == H)) {
                    out0[ox] = E; out0[ox + 1] = E; out0[ox + 2] = E;
                    out1[ox] = E; out1[ox + 1] = E; out1[ox + 2] = E;
                    out2[ox] = E; out2[ox + 1] = E; out2[ox + 2] = E;
                    continue;
                }
                Px A1 = rM2[x - 1], B1 = rM2[x], C1 = rM2[x + 1];
                Px A0 = rM1[x - 2], A  = rM1[x - 1], C = rM1[x + 1], C4 = rM1[x + 2];
                Px D0 = r0[x - 2],  F4 = r0[x + 2];
                Px G0 = rP1[x - 2], G  = rP1[x - 1], I = rP1[x + 1], I4 = rP1[x + 2];
                Px G5 = rP2[x - 1], H5 = rP2[x],     I5 = rP2[x + 1];

                Px e0 = E, e1 = E, e2 = E;
                Px e3 = E, e4 = E, e5 = E;
                Px e6 = E, e7 = E, e8 = E;
                xbr3_corner(e2, e5, e6, e7, e8, E, I, H, F, G, C, D, B, I5, H5, I4, F4, df, eq, m25, m50, m75);
                xbr3_corner(e0, e3, e8, e7, e6, E, G, D, H, A, I, B, F, G0, D0, G5, H5, df, eq, m25, m50, m75);
                xbr3_corner(e6, e3, e2, e1, e0, E, A, B, D, C, G, F, H, A1, B1, A0, D0, df, eq, m25, m50, m75);
                xbr3_corner(e8, e5, e0, e1, e2, E, C, F, B, I, A, H, D, C4, F4, C1, B1, df, eq, m25, m50, m75);

                out0[ox] = e0; out0[ox + 1] = e1; out0[ox + 2] = e2;
                out1[ox] = e3; out1[ox + 1] = e4; out1[ox + 2] = e5;
                out2[ox] = e6; out2[ox + 1] = e7; out2[ox + 2] = e8;
            }
            process_x(w - 2, w - 4, w - 3, w - 1, w - 1);
            process_x(w - 1, w - 3, w - 2, w - 1, w - 1);
        } else {
            for (int x = 0; x < w; ++x) {
                process_x(x, std::max(0, x - 2), std::max(0, x - 1), std::min(w - 1, x + 1), std::min(w - 1, x + 2));
            }
        }
    }
}

// ============================================================================
// Low-Jitter Worker Pool (Leaves CPU Headroom for SurfaceFlinger & Audio)
// ============================================================================
struct StripJob {
    const uint8_t* srcBytes = nullptr;
    size_t srcPitch = 0;
    void* dst = nullptr;
    int dstStride = 0;
    int w = 0;
    int h = 0;
    int scale = 2;
    bool is888 = false;
};

inline void execute_strip(const StripJob& job, int y0, int y1) {
    if (job.is888) {
        auto* out = static_cast<uint32_t*>(job.dst);
        if (job.scale == 2) {
            upscale_2x_strip(job.srcBytes, job.srcPitch, out, job.dstStride, job.w, job.h, y0, y1,
                             df888, eq888, mix25_888, mix50_888, mix75_888);
        } else {
            upscale_3x_strip(job.srcBytes, job.srcPitch, out, job.dstStride, job.w, job.h, y0, y1,
                             df888, eq888, mix25_888, mix50_888, mix75_888);
        }
    } else {
        auto* out = static_cast<uint16_t*>(job.dst);
        if (job.scale == 2) {
            upscale_2x_strip(job.srcBytes, job.srcPitch, out, job.dstStride, job.w, job.h, y0, y1,
                             df565, eq565, mix25_565, mix50_565, mix75_565);
        } else {
            upscale_3x_strip(job.srcBytes, job.srcPitch, out, job.dstStride, job.w, job.h, y0, y1,
                             df565, eq565, mix25_565, mix50_565, mix75_565);
        }
    }
}

class StripPool {
public:
    StripPool() {
        unsigned hw = std::thread::hardware_concurrency();
        // Always leave at least 1 core free for SurfaceFlinger + Audio to prevent microfreezes
        maxThreads_ = (hw >= 4) ? 3 : ((hw >= 2) ? 2 : 1);
        int workerCount = maxThreads_ - 1;
        workers_.reserve(workerCount);
        for (int i = 0; i < workerCount; ++i) {
            workers_.emplace_back([this, idx = i + 1]() { workerLoop(idx); });
        }
    }

    ~StripPool() {
        {
            std::lock_guard<std::mutex> lk(mu_);
            stop_ = true;
            generation_++;
        }
        cvStart_.notify_all();
        for (auto& t : workers_) {
            if (t.joinable()) t.join();
        }
    }

    void run(const StripJob& job, int desiredThreads) {
        int slices = std::min(desiredThreads, maxThreads_);
        slices = std::min(slices, job.h / 32);
        if (slices <= 1) {
            execute_strip(job, 0, job.h);
            return;
        }
        {
            std::lock_guard<std::mutex> lk(mu_);
            job_ = job;
            activeSlices_ = slices;
            remaining_.store(slices - 1, std::memory_order_release);
            generation_++;
        }
        cvStart_.notify_all();

        // Calling thread executes slice 0 immediately
        int y0 = 0;
        int y1 = job.h / slices;
        execute_strip(job, y0, y1);

        // Brief spin before sleeping to avoid futex wakeup stalls when worker finishes right behind us
        for (int spin = 0; spin < 256; ++spin) {
            if (remaining_.load(std::memory_order_acquire) == 0) return;
        }
        std::unique_lock<std::mutex> lk(mu_);
        cvDone_.wait(lk, [this]() { return remaining_.load(std::memory_order_acquire) == 0; });
    }

private:
    void workerLoop(int tid) {
        uint64_t seenGen = 0;
        while (true) {
            StripJob localJob;
            int slices = 1;
            {
                std::unique_lock<std::mutex> lk(mu_);
                cvStart_.wait(lk, [&]() { return stop_ || generation_ != seenGen; });
                if (stop_) return;
                seenGen = generation_;
                if (tid < activeSlices_) {
                    localJob = job_;
                    slices = activeSlices_;
                } else {
                    continue;
                }
            }
            int y0 = (localJob.h * tid) / slices;
            int y1 = (localJob.h * (tid + 1)) / slices;
            execute_strip(localJob, y0, y1);

            if (remaining_.fetch_sub(1, std::memory_order_acq_rel) == 1) {
                std::lock_guard<std::mutex> lk(mu_);
                cvDone_.notify_one();
            }
        }
    }

    int maxThreads_ = 3;
    std::vector<std::thread> workers_;
    std::mutex mu_;
    std::condition_variable cvStart_;
    std::condition_variable cvDone_;
    StripJob job_;
    uint64_t generation_ = 0;
    int activeSlices_ = 0;
    std::atomic<int> remaining_{0};
    bool stop_ = false;
};

// ============================================================================
// Proxy State Forwarding to Real Core
// ============================================================================
struct ProxyState {
    void* handle = nullptr;
    retro_environment_t hostEnv = nullptr;
    retro_video_refresh_t hostVideo = nullptr;

    void (*init)() = nullptr;
    void (*deinit)() = nullptr;
    unsigned (*api_version)() = nullptr;
    void (*get_system_info)(struct retro_system_info*) = nullptr;
    void (*get_system_av_info)(struct retro_system_av_info*) = nullptr;
    void (*set_controller_port_device)(unsigned, unsigned) = nullptr;
    void (*reset)() = nullptr;
    void (*run)() = nullptr;
    size_t (*serialize_size)() = nullptr;
    bool (*serialize)(void*, size_t) = nullptr;
    bool (*unserialize)(const void*, size_t) = nullptr;
    void (*cheat_reset)() = nullptr;
    void (*cheat_set)(unsigned, bool, const char*) = nullptr;
    bool (*load_game)(const struct retro_game_info*) = nullptr;
    void (*unload_game)() = nullptr;
    void* (*get_memory_data)(unsigned) = nullptr;
    size_t (*get_memory_size)(unsigned) = nullptr;
    void (*set_environment)(retro_environment_t) = nullptr;
    void (*set_video_refresh)(retro_video_refresh_t) = nullptr;
    void (*set_audio_sample)(retro_audio_sample_t) = nullptr;
    void (*set_audio_sample_batch)(retro_audio_sample_batch_t) = nullptr;
    void (*set_input_poll)(retro_input_poll_t) = nullptr;
    void (*set_input_state)(retro_input_state_t) = nullptr;

    retro_audio_sample_t pendingAudio = nullptr;
    retro_audio_sample_batch_t pendingAudioBatch = nullptr;
    retro_input_poll_t pendingInputPoll = nullptr;
    retro_input_state_t pendingInputState = nullptr;

    enum retro_pixel_format srcPixelFormat = RETRO_PIXEL_FORMAT_RGB565;
    int upscaleScale = 2; // 0 = passthrough (no scaling/format override), 1 = off, 2 = 2xBR, 3 = 3xBR
    bool passthrough = false;
    bool coreFailed = false;
    uint32_t frameTick = 0;

    retro_hw_context_reset_t realHwContextReset = nullptr;
    retro_hw_context_reset_t realHwContextDestroy = nullptr;

    std::vector<uint16_t> conv565;
    std::vector<uint16_t> out565;
    std::vector<uint32_t> out888;
    StripPool* pool = nullptr;
};

ProxyState g_state;

void guarded_hw_context_reset() {
    if (!g_state.realHwContextReset || g_state.coreFailed) return;
    try {
        g_state.realHwContextReset();
    } catch (const std::exception& e) {
        LOGE("Uncaught C++ exception in context_reset: %s", e.what());
        g_state.coreFailed = true;
        if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
    } catch (...) {
        LOGE("Uncaught unknown C++ exception in context_reset");
        g_state.coreFailed = true;
        if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
    }
}

void guarded_hw_context_destroy() {
    if (!g_state.realHwContextDestroy) return;
    try {
        g_state.realHwContextDestroy();
    } catch (...) {
        LOGE("Caught C++ exception in context_destroy");
    }
}

template <typename Fn>
bool load_sym(void* h, const char* name, Fn& out) {
    out = reinterpret_cast<Fn>(dlsym(h, name));
    if (!out) {
        LOGE("Missing symbol %s in real core", name);
        return false;
    }
    return true;
}

void refresh_upscale_mode() {
    if (!g_state.hostEnv) return;
    struct retro_variable v { "igruxa_upscale", nullptr };
    if (g_state.hostEnv(RETRO_ENVIRONMENT_GET_VARIABLE, &v) && v.value != nullptr) {
        if (std::strcmp(v.value, "passthrough") == 0) {
            g_state.passthrough = true;
            g_state.upscaleScale = 1;
        } else if (std::strcmp(v.value, "3x") == 0) {
            g_state.passthrough = false;
            g_state.upscaleScale = 3;
        } else if (std::strcmp(v.value, "2x") == 0) {
            g_state.passthrough = false;
            g_state.upscaleScale = 2;
        } else {
            g_state.passthrough = false;
            g_state.upscaleScale = 1;
        }
    }
}

bool proxy_environment(unsigned cmd, void* data) {
    if (cmd == RETRO_ENVIRONMENT_SET_HW_RENDER && data != nullptr) {
        auto* cb = static_cast<struct retro_hw_render_callback*>(data);
        g_state.passthrough = true;
        g_state.upscaleScale = 1;
        struct retro_hw_render_callback patched = *cb;
        g_state.realHwContextReset = cb->context_reset;
        g_state.realHwContextDestroy = cb->context_destroy;
        if (cb->context_reset) {
            patched.context_reset = &guarded_hw_context_reset;
        }
        if (cb->context_destroy) {
            patched.context_destroy = &guarded_hw_context_destroy;
        }
        bool ok = g_state.hostEnv ? g_state.hostEnv(cmd, &patched) : false;
        cb->get_current_framebuffer = patched.get_current_framebuffer;
        cb->get_proc_address = patched.get_proc_address;
        return ok;
    }
    if (g_state.passthrough) {
        return g_state.hostEnv ? g_state.hostEnv(cmd, data) : false;
    }
    if (cmd == RETRO_ENVIRONMENT_SET_PIXEL_FORMAT && data != nullptr) {
        auto fmt = *static_cast<enum retro_pixel_format*>(data);
        g_state.srcPixelFormat = fmt;
        enum retro_pixel_format hostFmt =
            (fmt == RETRO_PIXEL_FORMAT_XRGB8888) ? RETRO_PIXEL_FORMAT_XRGB8888 : RETRO_PIXEL_FORMAT_RGB565;
        return g_state.hostEnv ? g_state.hostEnv(cmd, &hostFmt) : true;
    }
    if ((cmd == RETRO_ENVIRONMENT_SET_GEOMETRY || cmd == RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO) && data != nullptr) {
        int sc = g_state.upscaleScale;
        if (cmd == RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO) {
            auto av = *static_cast<struct retro_system_av_info*>(data);
            if (av.geometry.aspect_ratio <= 0.0f && av.geometry.base_height > 0) {
                av.geometry.aspect_ratio = static_cast<float>(av.geometry.base_width) / static_cast<float>(av.geometry.base_height);
            }
            av.geometry.base_width *= static_cast<unsigned>(sc);
            av.geometry.base_height *= static_cast<unsigned>(sc);
            av.geometry.max_width *= 3;
            av.geometry.max_height *= 3;
            return g_state.hostEnv ? g_state.hostEnv(cmd, &av) : false;
        } else {
            auto geom = *static_cast<struct retro_game_geometry*>(data);
            if (geom.aspect_ratio <= 0.0f && geom.base_height > 0) {
                geom.aspect_ratio = static_cast<float>(geom.base_width) / static_cast<float>(geom.base_height);
            }
            geom.base_width *= static_cast<unsigned>(sc);
            geom.base_height *= static_cast<unsigned>(sc);
            geom.max_width *= 3;
            geom.max_height *= 3;
            return g_state.hostEnv ? g_state.hostEnv(cmd, &geom) : false;
        }
    }
    return g_state.hostEnv ? g_state.hostEnv(cmd, data) : false;
}

void proxy_video_refresh(const void* data, unsigned width, unsigned height, size_t pitch) {
    if (!g_state.hostVideo) return;
    if (g_state.passthrough || data == RETRO_HW_FRAME_BUFFER_VALID || data == nullptr || width == 0 || height == 0) {
#ifdef __ANDROID__
        if (data == RETRO_HW_FRAME_BUFFER_VALID) {
            if (!g_perf.rendererCaptured.load(std::memory_order_acquire)) {
                const GLubyte* r = glGetString(GL_RENDERER);
                if (r) {
                    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
                    g_perf.rendererName = reinterpret_cast<const char*>(r);
                }
                g_perf.rendererCaptured.store(true, std::memory_order_release);
            }
            // Play! resets m_validGlState = 0 on every FlipImpl/MarkNewFrame, so 14 glGet* sync queries
            // per frame are unnecessary pipeline stalls on tile-based mobile GPUs. Just enforce clean
            // GLES3 defaults before LibretroDroid draws, then unbind VAO/program afterwards.
            glBindVertexArray(0);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            glDisable(GL_SCISSOR_TEST);
            glDisable(GL_STENCIL_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_BLEND);
            glDisable(GL_DEPTH_TEST);
            glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            glActiveTexture(GL_TEXTURE0);

            if (g_perf.firstCbUs < 0 && g_perf.runStartNs > 0) {
                const int64_t nowNs = std::chrono::duration_cast<std::chrono::nanoseconds>(
                    std::chrono::steady_clock::now().time_since_epoch()
                ).count();
                g_perf.firstCbUs = (nowNs - g_perf.runStartNs) / 1000LL;
            }
            const auto tGl0 = std::chrono::steady_clock::now();
            g_state.hostVideo(data, width, height, pitch);
            const auto tGl1 = std::chrono::steady_clock::now();
            g_perf.glTickAccumUs += std::chrono::duration_cast<std::chrono::microseconds>(tGl1 - tGl0).count();
            perf_on_video_presented(true);

            glBindVertexArray(0);
            glUseProgram(0);
            glActiveTexture(GL_TEXTURE0);
            return;
        }
#endif
        const auto tGl0 = std::chrono::steady_clock::now();
        g_state.hostVideo(data, width, height, pitch);
        const auto tGl1 = std::chrono::steady_clock::now();
        g_perf.glTickAccumUs += std::chrono::duration_cast<std::chrono::microseconds>(tGl1 - tGl0).count();
        if (data != nullptr && width > 0 && height > 0) perf_on_video_presented(false);
        return;
    }

    const int scale = g_state.upscaleScale;
    if (scale <= 1 || width > 640 || height > 480) {
        if (g_state.srcPixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
            const int w = static_cast<int>(width);
            const int h = static_cast<int>(height);
            g_state.out565.resize(static_cast<size_t>(w) * h);
            const uint8_t* srcBytes = static_cast<const uint8_t*>(data);
            for (int y = 0; y < h; ++y) {
                const uint16_t* row = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                uint16_t* dst = g_state.out565.data() + y * w;
                for (int x = 0; x < w; ++x) dst[x] = conv_1555_to_565(row[x]);
            }
            g_state.hostVideo(g_state.out565.data(), width, height, static_cast<size_t>(w) * 2);
        } else {
            g_state.hostVideo(data, width, height, pitch);
        }
        return;
    }

    const int w = static_cast<int>(width);
    const int h = static_cast<int>(height);
    const int outW = w * scale;
    const int outH = h * scale;
    // 2xBR runs in ~1.5 ms on 1 thread (0 futex wakeup microfreezes); 3xBR splits across 2 threads
    const int desiredThreads = (scale == 2) ? 1 : 2;

    if (g_state.srcPixelFormat == RETRO_PIXEL_FORMAT_XRGB8888) {
        g_state.out888.resize(static_cast<size_t>(outW) * outH);
        StripJob job {
            static_cast<const uint8_t*>(data), pitch,
            g_state.out888.data(), outW, w, h, scale, true
        };
        if (g_state.pool) {
            g_state.pool->run(job, desiredThreads);
        } else {
            execute_strip(job, 0, h);
        }
        g_state.hostVideo(g_state.out888.data(), static_cast<unsigned>(outW), static_cast<unsigned>(outH), static_cast<size_t>(outW) * 4);
    } else {
        const uint8_t* srcBytes = static_cast<const uint8_t*>(data);
        size_t srcPitch = pitch;
        if (g_state.srcPixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
            g_state.conv565.resize(static_cast<size_t>(w) * h);
            for (int y = 0; y < h; ++y) {
                const uint16_t* row = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                uint16_t* dst = g_state.conv565.data() + y * w;
                for (int x = 0; x < w; ++x) dst[x] = conv_1555_to_565(row[x]);
            }
            srcBytes = reinterpret_cast<const uint8_t*>(g_state.conv565.data());
            srcPitch = static_cast<size_t>(w) * 2;
        }

        g_state.out565.resize(static_cast<size_t>(outW) * outH);
        StripJob job {
            srcBytes, srcPitch,
            g_state.out565.data(), outW, w, h, scale, false
        };
        if (g_state.pool) {
            g_state.pool->run(job, desiredThreads);
        } else {
            execute_strip(job, 0, h);
        }
        g_state.hostVideo(g_state.out565.data(), static_cast<unsigned>(outW), static_cast<unsigned>(outH), static_cast<size_t>(outW) * 2);
    }
}

void ensure_core_loaded() {
    if (g_state.handle != nullptr) return;

    std::string corePath;
    if (g_state.hostEnv) {
        struct retro_variable v { "igruxa_real_core", nullptr };
        if (g_state.hostEnv(RETRO_ENVIRONMENT_GET_VARIABLE, &v) && v.value != nullptr) {
            corePath = v.value;
        }
    }
    if (corePath.empty()) {
        corePath = "libfceumm.so";
    }
    refresh_upscale_mode();
    if (corePath.find("libplay") != std::string::npos) {
        g_state.passthrough = true;
        g_state.upscaleScale = 1;
    }

    g_state.handle = dlopen(corePath.c_str(), RTLD_LOCAL | RTLD_LAZY);
    if (!g_state.handle) {
        auto slash = corePath.rfind('/');
        if (slash != std::string::npos) {
            std::string base = corePath.substr(slash + 1);
            g_state.handle = dlopen(base.c_str(), RTLD_LOCAL | RTLD_LAZY);
        }
    }
    if (!g_state.handle) {
        const char* err = dlerror();
        LOGE("Failed to dlopen %s: %s", corePath.c_str(), err ? err : "unknown");
        set_last_error(err ? err : "dlopen failed");
        g_state.coreFailed = true;
        return;
    }

#ifdef __ANDROID__
    if (corePath.find("libplay") != std::string::npos) {
        JavaVM* vm = g_androidJavaVm.load(std::memory_order_acquire);
        if (!vm) {
            using GetCreatedVMsFn = jint (*)(JavaVM**, jsize, jsize*);
            auto* getCreated = reinterpret_cast<GetCreatedVMsFn>(dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs"));
            if (getCreated) {
                JavaVM* found[1] = {nullptr};
                jsize count = 0;
                if (getCreated(found, 1, &count) == JNI_OK && count > 0) {
                    vm = found[0];
                    g_androidJavaVm.store(vm, std::memory_order_release);
                }
            }
        }
        if (vm) {
            using SetJavaVmFn = void (*)(JavaVM*);
            auto* setJavaVm = reinterpret_cast<SetJavaVmFn>(
                dlsym(g_state.handle, "_ZN9Framework7CJavaVM9SetJavaVMEP7_JavaVM")
            );
            if (setJavaVm) {
                setJavaVm(vm);
                LOGI("Initialized Play! CJavaVM via SetJavaVM");
            } else {
                auto** mVmPtr = reinterpret_cast<JavaVM**>(
                    dlsym(g_state.handle, "_ZN9Framework7CJavaVM4m_vmE")
                );
                if (mVmPtr) {
                    *mVmPtr = vm;
                    LOGI("Initialized Play! CJavaVM::m_vm directly");
                } else {
                    LOGE("Could not find Play! CJavaVM symbol in libplay.so");
                }
            }
        } else {
            LOGE("JavaVM pointer unavailable for libplay.so initialization");
        }
    }
#endif

    load_sym(g_state.handle, "retro_init", g_state.init);
    load_sym(g_state.handle, "retro_deinit", g_state.deinit);
    load_sym(g_state.handle, "retro_api_version", g_state.api_version);
    load_sym(g_state.handle, "retro_get_system_info", g_state.get_system_info);
    load_sym(g_state.handle, "retro_get_system_av_info", g_state.get_system_av_info);
    load_sym(g_state.handle, "retro_set_controller_port_device", g_state.set_controller_port_device);
    load_sym(g_state.handle, "retro_reset", g_state.reset);
    load_sym(g_state.handle, "retro_run", g_state.run);
    load_sym(g_state.handle, "retro_serialize_size", g_state.serialize_size);
    load_sym(g_state.handle, "retro_serialize", g_state.serialize);
    load_sym(g_state.handle, "retro_unserialize", g_state.unserialize);
    load_sym(g_state.handle, "retro_cheat_reset", g_state.cheat_reset);
    load_sym(g_state.handle, "retro_cheat_set", g_state.cheat_set);
    load_sym(g_state.handle, "retro_load_game", g_state.load_game);
    load_sym(g_state.handle, "retro_unload_game", g_state.unload_game);
    load_sym(g_state.handle, "retro_get_memory_data", g_state.get_memory_data);
    load_sym(g_state.handle, "retro_get_memory_size", g_state.get_memory_size);
    load_sym(g_state.handle, "retro_set_environment", g_state.set_environment);
    load_sym(g_state.handle, "retro_set_video_refresh", g_state.set_video_refresh);
    load_sym(g_state.handle, "retro_set_audio_sample", g_state.set_audio_sample);
    load_sym(g_state.handle, "retro_set_audio_sample_batch", g_state.set_audio_sample_batch);
    load_sym(g_state.handle, "retro_set_input_poll", g_state.set_input_poll);
    load_sym(g_state.handle, "retro_set_input_state", g_state.set_input_state);

    if (g_state.set_environment) g_state.set_environment(&proxy_environment);
    if (g_state.set_video_refresh) g_state.set_video_refresh(&proxy_video_refresh);
    if (g_state.set_audio_sample && g_state.pendingAudio) g_state.set_audio_sample(g_state.pendingAudio);
    if (g_state.set_audio_sample_batch && g_state.pendingAudioBatch) g_state.set_audio_sample_batch(g_state.pendingAudioBatch);
    if (g_state.set_input_poll && g_state.pendingInputPoll) g_state.set_input_poll(g_state.pendingInputPoll);
    if (g_state.set_input_state && g_state.pendingInputState) g_state.set_input_state(g_state.pendingInputState);

    if (!g_state.passthrough && !g_state.pool) {
        g_state.pool = new StripPool();
    }
}

} // namespace

extern "C" {

void retro_set_environment(retro_environment_t cb) {
    g_state.hostEnv = cb;
}

void retro_set_video_refresh(retro_video_refresh_t cb) {
    g_state.hostVideo = cb;
}

void retro_set_audio_sample(retro_audio_sample_t cb) {
    g_state.pendingAudio = cb;
    if (g_state.set_audio_sample) g_state.set_audio_sample(cb);
}

void retro_set_audio_sample_batch(retro_audio_sample_batch_t cb) {
    g_state.pendingAudioBatch = cb;
    if (g_state.set_audio_sample_batch) g_state.set_audio_sample_batch(cb);
}

void retro_set_input_poll(retro_input_poll_t cb) {
    g_state.pendingInputPoll = cb;
    if (g_state.set_input_poll) g_state.set_input_poll(cb);
}

void retro_set_input_state(retro_input_state_t cb) {
    g_state.pendingInputState = cb;
    if (g_state.set_input_state) g_state.set_input_state(cb);
}

unsigned retro_api_version(void) {
    return g_state.api_version ? g_state.api_version() : RETRO_API_VERSION;
}

void retro_init(void) {
    clear_last_error();
    reset_perf_monitor();
    ensure_core_loaded();
    if (!g_state.init || g_state.coreFailed) return;
    try {
        g_state.init();
        if (g_state.passthrough && g_state.handle) {
            bind_play_asset_manager(g_state.handle);
            install_audio_ring_hook(g_state.handle);
            install_ps2_perf_hooks(g_state.handle);
        }
    } catch (const std::exception& e) {
        LOGE("Uncaught exception in retro_init: %s", e.what());
        set_last_error(e.what());
        g_state.coreFailed = true;
    } catch (...) {
        LOGE("Uncaught exception in retro_init");
        set_last_error("Uncaught exception in retro_init");
        g_state.coreFailed = true;
    }
}

void retro_deinit(void) {
    uninstall_ps2_perf_hooks();
    uninstall_audio_ring_hook();
    if (g_state.deinit) {
        try { g_state.deinit(); } catch (...) {}
    }
    delete g_state.pool;
    g_state.pool = nullptr;
    if (g_state.handle) {
        dlclose(g_state.handle);
    }
    g_state = ProxyState{};
    reset_perf_monitor();
}

void retro_get_system_info(struct retro_system_info* info) {
    ensure_core_loaded();
    if (g_state.get_system_info && info) {
        g_state.get_system_info(info);
    } else if (info) {
        info->library_name = "IGRUXA Upscaler";
        info->library_version = "2.0";
        info->valid_extensions = "nes|bin|md|gen|smd";
        info->need_fullpath = false;
        info->block_extract = false;
    }
}

void retro_get_system_av_info(struct retro_system_av_info* info) {
    if (!g_state.get_system_av_info || !info) return;
    try {
        g_state.get_system_av_info(info);
    } catch (...) {
        g_state.coreFailed = true;
        return;
    }
    if (info->geometry.aspect_ratio <= 0.0f && info->geometry.base_height > 0) {
        info->geometry.aspect_ratio =
            static_cast<float>(info->geometry.base_width) / static_cast<float>(info->geometry.base_height);
    }
    if (g_state.passthrough) return;
    refresh_upscale_mode();
    int sc = g_state.upscaleScale;
    info->geometry.base_width *= static_cast<unsigned>(sc);
    info->geometry.base_height *= static_cast<unsigned>(sc);
    info->geometry.max_width *= 3;
    info->geometry.max_height *= 3;
}

void retro_set_controller_port_device(unsigned port, unsigned device) {
    if (g_state.set_controller_port_device && !g_state.coreFailed) {
        try { g_state.set_controller_port_device(port, device); } catch (...) {}
    }
}

void retro_reset(void) {
    clear_audio_ring();
    if (g_state.reset && !g_state.coreFailed) {
        try { g_state.reset(); } catch (...) { g_state.coreFailed = true; }
    }
}

void retro_run(void) {
    if (g_state.coreFailed) return;
    // Poll Libretro variable only at startup and every 15 frames (~4x/s) to avoid LOGD IPC stalls
    if (!g_state.passthrough && (g_state.frameTick < 4 || (g_state.frameTick & 15u) == 0u)) {
        refresh_upscale_mode();
    }
    g_state.frameTick++;
    if (g_state.run) {
        g_perf.glTickAccumUs = 0;
        g_perf.firstCbUs = -1;
        const auto tRun0 = std::chrono::steady_clock::now();
        g_perf.runStartNs = std::chrono::duration_cast<std::chrono::nanoseconds>(tRun0.time_since_epoch()).count();
        cpu_affinity_tick(g_state.frameTick);
        const int64_t tCpu0 = thread_cpu_now_ns();
        ps2_tuner_before_retro_run();
        try {
            g_state.run();
        } catch (const std::exception& e) {
            LOGE("Uncaught exception in retro_run: %s", e.what());
            set_last_error(e.what());
            g_state.coreFailed = true;
            if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
            return;
        } catch (...) {
            LOGE("Uncaught unknown exception in retro_run");
            set_last_error("Uncaught unknown exception in retro_run");
            g_state.coreFailed = true;
            if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
            return;
        }
        const int64_t tCpu1 = thread_cpu_now_ns();
        const auto tRun1 = std::chrono::steady_clock::now();
        const int64_t totalRunUs = std::chrono::duration_cast<std::chrono::microseconds>(tRun1 - tRun0).count();
        const int64_t cpuRunUs = (tCpu1 > tCpu0) ? ((tCpu1 - tCpu0) / 1000LL) : 0;
        perf_record_run_sample(totalRunUs, g_perf.glTickAccumUs, cpuRunUs, g_perf.firstCbUs);

        sola_drain_and_send(totalRunUs, g_state.pendingAudioBatch);
    }
}

size_t retro_serialize_size(void) {
    if (!g_state.serialize_size || g_state.coreFailed) return 0;
    try { return g_state.serialize_size(); } catch (...) { return 0; }
}

bool retro_serialize(void* data, size_t size) {
    if (!g_state.serialize || g_state.coreFailed) return false;
    try { return g_state.serialize(data, size); } catch (...) { return false; }
}

bool retro_unserialize(const void* data, size_t size) {
    if (!g_state.unserialize || g_state.coreFailed) return false;
    try { return g_state.unserialize(data, size); } catch (...) { return false; }
}

void retro_cheat_reset(void) {
    if (g_state.cheat_reset && !g_state.coreFailed) {
        try { g_state.cheat_reset(); } catch (...) {}
    }
}

void retro_cheat_set(unsigned index, bool enabled, const char* code) {
    if (g_state.cheat_set && !g_state.coreFailed) {
        try { g_state.cheat_set(index, enabled, code); } catch (...) {}
    }
}

bool retro_load_game(const struct retro_game_info* game) {
    ensure_core_loaded();
    if (g_state.coreFailed || !g_state.load_game) return false;
    if (!g_state.passthrough) refresh_upscale_mode();
    try {
        return g_state.load_game(game);
    } catch (const std::exception& e) {
        LOGE("Uncaught exception in retro_load_game: %s", e.what());
        set_last_error(e.what());
        g_state.coreFailed = true;
        return false;
    } catch (...) {
        LOGE("Uncaught unknown exception in retro_load_game");
        set_last_error("Uncaught unknown exception in retro_load_game");
        g_state.coreFailed = true;
        return false;
    }
}

void retro_unload_game(void) {
    clear_audio_ring();
    if (g_state.unload_game) {
        try { g_state.unload_game(); } catch (...) {}
    }
}

void* retro_get_memory_data(unsigned id) {
    if (!g_state.get_memory_data || g_state.coreFailed) return nullptr;
    try { return g_state.get_memory_data(id); } catch (...) { return nullptr; }
}

size_t retro_get_memory_size(unsigned id) {
    if (!g_state.get_memory_size || g_state.coreFailed) return 0;
    try { return g_state.get_memory_size(id); } catch (...) { return 0; }
}

} // extern "C"
