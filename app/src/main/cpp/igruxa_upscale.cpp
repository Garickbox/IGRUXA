#include <algorithm>
#include <atomic>
#include <cmath>
#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <thread>
#include <type_traits>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#include <android/hardware_buffer.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#define VK_USE_PLATFORM_ANDROID_KHR
#include <vulkan/vulkan.h>
#include <jni.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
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
static std::atomic<AAssetManager*> g_androidAssetManager{nullptr};
static jobject g_assetManagerGlobalRef = nullptr;
#else
#define LOGI(...) do {} while (0)
#define LOGE(...) do {} while (0)
#endif

// ============================================================================
// Minimal self-contained Libretro ABI definitions (RETRO_API_VERSION == 1)
// ============================================================================
extern "C" {

#define RETRO_API_VERSION 1
#define RETRO_ENVIRONMENT_EXPERIMENTAL 0x10000u

enum retro_pixel_format {
    RETRO_PIXEL_FORMAT_0RGB1555 = 0,
    RETRO_PIXEL_FORMAT_XRGB8888 = 1,
    RETRO_PIXEL_FORMAT_RGB565   = 2
};

enum retro_log_level {
    RETRO_LOG_DEBUG = 0,
    RETRO_LOG_INFO  = 1,
    RETRO_LOG_WARN  = 2,
    RETRO_LOG_ERROR = 3
};

enum retro_hw_context_type {
    RETRO_HW_CONTEXT_NONE             = 0,
    RETRO_HW_CONTEXT_OPENGL           = 1,
    RETRO_HW_CONTEXT_OPENGLES2        = 2,
    RETRO_HW_CONTEXT_OPENGL_CORE      = 3,
    RETRO_HW_CONTEXT_OPENGLES3        = 4,
    RETRO_HW_CONTEXT_OPENGLES_VERSION = 5,
    RETRO_HW_CONTEXT_VULKAN           = 6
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
    RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER = (40u | RETRO_ENVIRONMENT_EXPERIMENTAL),
    RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE = (41u | RETRO_ENVIRONMENT_EXPERIMENTAL),
    RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS = 42,
    RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE = (43u | RETRO_ENVIRONMENT_EXPERIMENTAL),
    RETRO_ENVIRONMENT_SET_HW_SHARED_CONTEXT = (44u | RETRO_ENVIRONMENT_EXPERIMENTAL),
    RETRO_ENVIRONMENT_GET_INPUT_BITMASKS = (51u | RETRO_ENVIRONMENT_EXPERIMENTAL),
    RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER = 56,
    RETRO_ENVIRONMENT_GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT = (73u | RETRO_ENVIRONMENT_EXPERIMENTAL)
};

#ifndef RETRO_DEVICE_JOYPAD
#define RETRO_DEVICE_JOYPAD 1u
#endif
#ifndef RETRO_DEVICE_ANALOG
#define RETRO_DEVICE_ANALOG 5u
#endif
#ifndef RETRO_DEVICE_INDEX_ANALOG_BUTTON
#define RETRO_DEVICE_INDEX_ANALOG_BUTTON 2u
#endif
#ifndef RETRO_DEVICE_ID_JOYPAD_MASK
#define RETRO_DEVICE_ID_JOYPAD_MASK 256u
#endif

#ifndef RETRO_HW_FRAME_BUFFER_VALID
#define RETRO_HW_FRAME_BUFFER_VALID ((void*)-1)
#endif

typedef void (*retro_hw_context_reset_t)(void);
typedef uintptr_t (*retro_hw_get_current_framebuffer_t)(void);
typedef void (*retro_proc_address_t)(void);
typedef retro_proc_address_t (*retro_hw_get_proc_address_t)(const char *sym);
typedef void (*retro_log_printf_t)(enum retro_log_level level, const char *fmt, ...);

struct retro_log_callback {
    retro_log_printf_t log;
};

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

#ifdef __ANDROID__
#define RETRO_HW_RENDER_INTERFACE_VULKAN_TYPE 0
#define RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION 5
#define RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN_TYPE 0
#define RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN_VERSION 2

struct retro_vulkan_image {
    VkImageView image_view;
    VkImageLayout image_layout;
    VkImageViewCreateInfo create_info;
};

typedef void (*retro_vulkan_set_image_t)(
    void *handle,
    const struct retro_vulkan_image *image,
    uint32_t num_semaphores,
    const VkSemaphore *semaphores,
    uint32_t src_queue_family
);
typedef uint32_t (*retro_vulkan_get_sync_index_t)(void *handle);
typedef uint32_t (*retro_vulkan_get_sync_index_mask_t)(void *handle);
typedef void (*retro_vulkan_set_command_buffers_t)(
    void *handle,
    uint32_t num_cmd,
    const VkCommandBuffer *cmd
);
typedef void (*retro_vulkan_wait_sync_index_t)(void *handle);
typedef void (*retro_vulkan_lock_queue_t)(void *handle);
typedef void (*retro_vulkan_unlock_queue_t)(void *handle);
typedef void (*retro_vulkan_set_signal_semaphore_t)(void *handle, VkSemaphore semaphore);
typedef const VkApplicationInfo *(*retro_vulkan_get_application_info_t)(void);

struct retro_vulkan_context {
    VkPhysicalDevice gpu;
    VkDevice device;
    VkQueue queue;
    uint32_t queue_family_index;
    VkQueue presentation_queue;
    uint32_t presentation_queue_family_index;
};

typedef bool (*retro_vulkan_create_device_t)(
    struct retro_vulkan_context *context,
    VkInstance instance,
    VkPhysicalDevice gpu,
    VkSurfaceKHR surface,
    PFN_vkGetInstanceProcAddr get_instance_proc_addr,
    const char **required_device_extensions,
    unsigned num_required_device_extensions,
    const char **required_device_layers,
    unsigned num_required_device_layers,
    const VkPhysicalDeviceFeatures *required_features
);
typedef void (*retro_vulkan_destroy_device_t)(void);
typedef VkInstance (*retro_vulkan_create_instance_wrapper_t)(
    void *opaque,
    const VkInstanceCreateInfo *create_info
);
typedef VkInstance (*retro_vulkan_create_instance_t)(
    PFN_vkGetInstanceProcAddr get_instance_proc_addr,
    const VkApplicationInfo *app,
    retro_vulkan_create_instance_wrapper_t create_instance_wrapper,
    void *opaque
);
typedef VkDevice (*retro_vulkan_create_device_wrapper_t)(
    VkPhysicalDevice gpu,
    void *opaque,
    const VkDeviceCreateInfo *create_info
);
typedef bool (*retro_vulkan_create_device2_t)(
    struct retro_vulkan_context *context,
    VkInstance instance,
    VkPhysicalDevice gpu,
    VkSurfaceKHR surface,
    PFN_vkGetInstanceProcAddr get_instance_proc_addr,
    retro_vulkan_create_device_wrapper_t create_device_wrapper,
    void *opaque
);

struct retro_hw_render_context_negotiation_interface {
    unsigned interface_type;
    unsigned interface_version;
};

struct retro_hw_render_context_negotiation_interface_vulkan {
    unsigned interface_type;
    unsigned interface_version;
    retro_vulkan_get_application_info_t get_application_info;
    retro_vulkan_create_device_t create_device;
    retro_vulkan_destroy_device_t destroy_device;
    retro_vulkan_create_instance_t create_instance;
    retro_vulkan_create_device2_t create_device2;
};

struct retro_hw_render_interface_vulkan {
    unsigned interface_type;
    unsigned interface_version;
    void *handle;
    VkInstance instance;
    VkPhysicalDevice gpu;
    VkDevice device;
    PFN_vkGetDeviceProcAddr get_device_proc_addr;
    PFN_vkGetInstanceProcAddr get_instance_proc_addr;
    VkQueue queue;
    unsigned queue_index;
    retro_vulkan_set_image_t set_image;
    retro_vulkan_get_sync_index_t get_sync_index;
    retro_vulkan_get_sync_index_mask_t get_sync_index_mask;
    retro_vulkan_set_command_buffers_t set_command_buffers;
    retro_vulkan_wait_sync_index_t wait_sync_index;
    retro_vulkan_lock_queue_t lock_queue;
    retro_vulkan_unlock_queue_t unlock_queue;
    retro_vulkan_set_signal_semaphore_t set_signal_semaphore;
};
#endif

} // extern "C"

#ifdef __ANDROID__
// ============================================================================
// Telemetry, CPU Topology Pinning, GLES3 State Guard & Vulkan -> GLES3 Bridge
// ============================================================================
namespace {

struct PerfMonitor {
    std::mutex metaMutex;
    std::string rendererName;
    std::string lastError;
    std::atomic<bool> rendererCaptured{false};
    std::atomic<bool> hwActive{false};
    std::atomic<bool> vkActive{false};
    std::atomic<bool> ahbZeroCopy{false};
    std::atomic<bool> glesSharedGuard{false};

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

struct CpuAffinityState {
    std::atomic<bool> initialized{false};
    std::atomic<bool> enabled{false};
    std::atomic<bool> active{false};
    cpu_set_t emuBigSet{};
    cpu_set_t gsRenderSet{};
    cpu_set_t littleSet{};
    uint64_t lastScanTick = 0;
};

PerfMonitor g_perf;
CpuAffinityState g_cpuAff;
retro_log_printf_t g_hostLogCb = nullptr;

void set_last_error(const char* msg) {
    if (!msg || !*msg) return;
    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
    g_perf.lastError = msg;
}

void clear_last_error() {
    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
    g_perf.lastError.clear();
}

void set_renderer_label(const std::string& label) {
    std::lock_guard<std::mutex> lk(g_perf.metaMutex);
    g_perf.rendererName = label;
    g_perf.rendererCaptured.store(true, std::memory_order_release);
}

void proxy_retro_log(enum retro_log_level level, const char* fmt, ...) {
    if (!fmt) return;
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);

    size_t len = std::strlen(buf);
    while (len > 0 && (buf[len - 1] == '\n' || buf[len - 1] == '\r')) {
        buf[--len] = '\0';
    }
    if (len == 0) return;

    const int prio = (level == RETRO_LOG_ERROR) ? ANDROID_LOG_ERROR
        : (level == RETRO_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO);
    __android_log_print(prio, "IGRUXA_CORE", "%s", buf);

    if (level == RETRO_LOG_ERROR) {
        set_last_error(buf);
    }
    if (g_hostLogCb) {
        g_hostLogCb(level, "%s\n", buf);
    }
}

void reset_perf_monitor() {
    g_perf.fpsX10.store(0, std::memory_order_relaxed);
    g_perf.runHzX10.store(0, std::memory_order_relaxed);
    g_perf.emuAvgUs.store(0, std::memory_order_relaxed);
    g_perf.emuMaxUs.store(0, std::memory_order_relaxed);
    g_perf.glAvgUs.store(0, std::memory_order_relaxed);
    g_perf.cpuAvgUs.store(0, std::memory_order_relaxed);
    g_perf.preCbAvgUs.store(0, std::memory_order_relaxed);
    g_perf.hwActive.store(false, std::memory_order_relaxed);
    g_perf.vkActive.store(false, std::memory_order_relaxed);
    g_perf.ahbZeroCopy.store(false, std::memory_order_relaxed);
    g_perf.glesSharedGuard.store(false, std::memory_order_relaxed);
    g_perf.rendererCaptured.store(false, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lk(g_perf.metaMutex);
        g_perf.rendererName.clear();
    }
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

    CPU_ZERO(&g_cpuAff.emuBigSet);
    CPU_ZERO(&g_cpuAff.gsRenderSet);
    CPU_ZERO(&g_cpuAff.littleSet);
    for (int c : littleCpus) CPU_SET(c, &g_cpuAff.littleSet);

    if (bigCpus.size() == 2) {
        // Keep primary EE/VM thread on big0 and MTVU/GS/render threads on big1 so heavy 3D runs in parallel
        CPU_SET(bigCpus[0], &g_cpuAff.emuBigSet);
        CPU_SET(bigCpus[1], &g_cpuAff.gsRenderSet);
    } else {
        for (int c : bigCpus) {
            CPU_SET(c, &g_cpuAff.emuBigSet);
            CPU_SET(c, &g_cpuAff.gsRenderSet);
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

    // Keep retro_run / GL / MTGS thread on big render core(s)
    sched_setaffinity(0, sizeof(cpu_set_t), &g_cpuAff.gsRenderSet);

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

        if (
            std::strncmp(comm, "CPU Thread", 10) == 0 ||
            std::strncmp(comm, "EE", 2) == 0 ||
            std::strncmp(comm, "PS2VM", 5) == 0
        ) {
            sched_setaffinity(tid, sizeof(cpu_set_t), &g_cpuAff.emuBigSet);
        } else if (
            std::strncmp(comm, "MTVU", 4) == 0 ||
            std::strncmp(comm, "GS", 2) == 0 ||
            std::strncmp(comm, "VU", 2) == 0
        ) {
            sched_setaffinity(tid, sizeof(cpu_set_t), &g_cpuAff.gsRenderSet);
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

void perf_on_video_presented(bool isHw) {
    if (isHw) g_perf.hwActive.store(true, std::memory_order_relaxed);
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

// ----------------------------------------------------------------------------
// GLES3 Shared-Context State Guard (isolates GSDeviceOGL from LibretroDroid)
// ----------------------------------------------------------------------------
#ifndef GL_PROGRAM_PIPELINE_BINDING
#define GL_PROGRAM_PIPELINE_BINDING 0x825A
#endif
#ifndef GL_TEXTURE_WIDTH
#define GL_TEXTURE_WIDTH 0x1000
#endif
#ifndef GL_TEXTURE_HEIGHT
#define GL_TEXTURE_HEIGHT 0x1001
#endif
#ifndef VK_QUEUE_FAMILY_FOREIGN_EXT
#define VK_QUEUE_FAMILY_FOREIGN_EXT (~2U)
#endif

using PfnGlBindProgramPipeline = void (*)(GLuint);
using PfnGlGetTexLevelParameteriv = void (*)(GLenum, GLint, GLenum, GLint*);

struct Gles31Procs {
    bool resolved = false;
    PfnGlBindProgramPipeline bindProgramPipeline = nullptr;
    PfnGlGetTexLevelParameteriv getTexLevelParameteriv = nullptr;
};
Gles31Procs g_gl31;

inline void ensure_gl31_procs() {
    if (g_gl31.resolved) return;
    g_gl31.bindProgramPipeline = reinterpret_cast<PfnGlBindProgramPipeline>(
        eglGetProcAddress("glBindProgramPipeline")
    );
    g_gl31.getTexLevelParameteriv = reinterpret_cast<PfnGlGetTexLevelParameteriv>(
        eglGetProcAddress("glGetTexLevelParameteriv")
    );
    g_gl31.resolved = true;
}

inline void safe_glBindProgramPipeline(GLuint pipeline) {
    ensure_gl31_procs();
    if (g_gl31.bindProgramPipeline) {
        g_gl31.bindProgramPipeline(pipeline);
    }
}

inline bool safe_glGetTexLevelParameteriv(GLenum target, GLint level, GLenum pname, GLint* params) {
    ensure_gl31_procs();
    if (!g_gl31.getTexLevelParameteriv) return false;
    g_gl31.getTexLevelParameteriv(target, level, pname, params);
    return true;
}

struct GlesStateSnapshot {
    bool valid = false;
    GLint drawFbo = 0;
    GLint readFbo = 0;
    GLint drawBuf0 = GL_BACK;
    GLint readBuf = GL_BACK;
    GLint vao = 0;
    GLint program = 0;
    GLint programPipeline = 0;
    GLint arrayBuf = 0;
    GLint elemArrayBuf = 0;
    GLint pixelUnpackBuf = 0;
    GLint pixelPackBuf = 0;
    GLint uniformBuf = 0;
    GLint activeTex = GL_TEXTURE0;
    GLint numTexUnits = 8;
    GLint tex2d[16]{};
    GLint sampler[16]{};
    GLint viewport[4]{};
    GLint scissorBox[4]{};
    GLboolean scissorTest = GL_FALSE;
    GLboolean depthTest = GL_FALSE;
    GLboolean depthMask = GL_TRUE;
    GLint depthFunc = GL_LESS;
    GLboolean stencilTest = GL_FALSE;
    GLboolean cullFace = GL_FALSE;
    GLboolean rasterDiscard = GL_FALSE;
    GLboolean primRestart = GL_FALSE;
    GLboolean blend = GL_FALSE;
    GLint blendSrcRgb = GL_ONE;
    GLint blendDstRgb = GL_ZERO;
    GLint blendSrcAlpha = GL_ONE;
    GLint blendDstAlpha = GL_ZERO;
    GLint blendEqRgb = GL_FUNC_ADD;
    GLint blendEqAlpha = GL_FUNC_ADD;
    GLboolean colorMask[4]{GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE};
    GLint unpackAlignment = 4;
    GLint packAlignment = 4;
    GLint unpackRowLength = 0;
    GLint unpackSkipPixels = 0;
    GLint unpackSkipRows = 0;
};

struct GlesGuardContext {
    bool enabled = false;
    GlesStateSnapshot coreState;
    GlesStateSnapshot hostState;

    static int maxTexUnits() {
        GLint units = 8;
        glGetIntegerv(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS, &units);
        if (units < 8) units = 8;
        if (units > 16) units = 16;
        return units;
    }

    static void capture(GlesStateSnapshot& s) {
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &s.drawFbo);
        glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &s.readFbo);
        glGetIntegerv(GL_DRAW_BUFFER0, &s.drawBuf0);
        glGetIntegerv(GL_READ_BUFFER, &s.readBuf);
        glGetIntegerv(GL_VERTEX_ARRAY_BINDING, &s.vao);
        glGetIntegerv(GL_CURRENT_PROGRAM, &s.program);
        glGetIntegerv(GL_PROGRAM_PIPELINE_BINDING, &s.programPipeline);
        glGetIntegerv(GL_ARRAY_BUFFER_BINDING, &s.arrayBuf);
        glGetIntegerv(GL_ELEMENT_ARRAY_BUFFER_BINDING, &s.elemArrayBuf);
        glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &s.pixelUnpackBuf);
        glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &s.pixelPackBuf);
        glGetIntegerv(GL_UNIFORM_BUFFER_BINDING, &s.uniformBuf);
        glGetIntegerv(GL_ACTIVE_TEXTURE, &s.activeTex);
        s.numTexUnits = maxTexUnits();
        for (int i = 0; i < s.numTexUnits; ++i) {
            glActiveTexture(static_cast<GLenum>(GL_TEXTURE0 + i));
            glGetIntegerv(GL_TEXTURE_BINDING_2D, &s.tex2d[i]);
            glGetIntegerv(GL_SAMPLER_BINDING, &s.sampler[i]);
        }
        glActiveTexture(static_cast<GLenum>(s.activeTex));
        glGetIntegerv(GL_VIEWPORT, s.viewport);
        glGetIntegerv(GL_SCISSOR_BOX, s.scissorBox);
        s.scissorTest = glIsEnabled(GL_SCISSOR_TEST);
        s.depthTest = glIsEnabled(GL_DEPTH_TEST);
        glGetBooleanv(GL_DEPTH_WRITEMASK, &s.depthMask);
        glGetIntegerv(GL_DEPTH_FUNC, &s.depthFunc);
        s.stencilTest = glIsEnabled(GL_STENCIL_TEST);
        s.cullFace = glIsEnabled(GL_CULL_FACE);
        s.rasterDiscard = glIsEnabled(GL_RASTERIZER_DISCARD);
        s.primRestart = glIsEnabled(GL_PRIMITIVE_RESTART_FIXED_INDEX);
        s.blend = glIsEnabled(GL_BLEND);
        glGetIntegerv(GL_BLEND_SRC_RGB, &s.blendSrcRgb);
        glGetIntegerv(GL_BLEND_DST_RGB, &s.blendDstRgb);
        glGetIntegerv(GL_BLEND_SRC_ALPHA, &s.blendSrcAlpha);
        glGetIntegerv(GL_BLEND_DST_ALPHA, &s.blendDstAlpha);
        glGetIntegerv(GL_BLEND_EQUATION_RGB, &s.blendEqRgb);
        glGetIntegerv(GL_BLEND_EQUATION_ALPHA, &s.blendEqAlpha);
        glGetBooleanv(GL_COLOR_WRITEMASK, s.colorMask);
        glGetIntegerv(GL_UNPACK_ALIGNMENT, &s.unpackAlignment);
        glGetIntegerv(GL_PACK_ALIGNMENT, &s.packAlignment);
        glGetIntegerv(GL_UNPACK_ROW_LENGTH, &s.unpackRowLength);
        glGetIntegerv(GL_UNPACK_SKIP_PIXELS, &s.unpackSkipPixels);
        glGetIntegerv(GL_UNPACK_SKIP_ROWS, &s.unpackSkipRows);
        s.valid = true;
    }

    static void restore(const GlesStateSnapshot& s) {
        if (!s.valid) return;
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, static_cast<GLuint>(s.drawFbo));
        glBindFramebuffer(GL_READ_FRAMEBUFFER, static_cast<GLuint>(s.readFbo));
        if (s.drawFbo != 0) {
            const GLenum b = (s.drawBuf0 != GL_NONE) ? static_cast<GLenum>(s.drawBuf0) : GL_COLOR_ATTACHMENT0;
            glDrawBuffers(1, &b);
        } else if (s.drawBuf0 == GL_BACK || s.drawBuf0 == GL_NONE) {
            const GLenum b = static_cast<GLenum>(s.drawBuf0);
            glDrawBuffers(1, &b);
        }
        if (s.readFbo != 0 || s.readBuf == GL_BACK || s.readBuf == GL_NONE) {
            glReadBuffer(static_cast<GLenum>(s.readBuf));
        }
        safe_glBindProgramPipeline(static_cast<GLuint>(s.programPipeline));
        glBindVertexArray(static_cast<GLuint>(s.vao));
        glUseProgram(static_cast<GLuint>(s.program));
        glBindBuffer(GL_ARRAY_BUFFER, static_cast<GLuint>(s.arrayBuf));
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, static_cast<GLuint>(s.elemArrayBuf));
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, static_cast<GLuint>(s.pixelUnpackBuf));
        glBindBuffer(GL_PIXEL_PACK_BUFFER, static_cast<GLuint>(s.pixelPackBuf));
        glBindBuffer(GL_UNIFORM_BUFFER, static_cast<GLuint>(s.uniformBuf));
        for (int i = 0; i < s.numTexUnits; ++i) {
            glActiveTexture(static_cast<GLenum>(GL_TEXTURE0 + i));
            glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(s.tex2d[i]));
            glBindSampler(static_cast<GLuint>(i), static_cast<GLuint>(s.sampler[i]));
        }
        glActiveTexture(static_cast<GLenum>(s.activeTex));
        glViewport(s.viewport[0], s.viewport[1], s.viewport[2], s.viewport[3]);
        glScissor(s.scissorBox[0], s.scissorBox[1], s.scissorBox[2], s.scissorBox[3]);
        if (s.scissorTest) glEnable(GL_SCISSOR_TEST); else glDisable(GL_SCISSOR_TEST);
        if (s.depthTest) glEnable(GL_DEPTH_TEST); else glDisable(GL_DEPTH_TEST);
        glDepthMask(s.depthMask);
        glDepthFunc(static_cast<GLenum>(s.depthFunc));
        if (s.stencilTest) glEnable(GL_STENCIL_TEST); else glDisable(GL_STENCIL_TEST);
        if (s.cullFace) glEnable(GL_CULL_FACE); else glDisable(GL_CULL_FACE);
        if (s.rasterDiscard) glEnable(GL_RASTERIZER_DISCARD); else glDisable(GL_RASTERIZER_DISCARD);
        if (s.primRestart) glEnable(GL_PRIMITIVE_RESTART_FIXED_INDEX); else glDisable(GL_PRIMITIVE_RESTART_FIXED_INDEX);
        if (s.blend) glEnable(GL_BLEND); else glDisable(GL_BLEND);
        glBlendFuncSeparate(
            static_cast<GLenum>(s.blendSrcRgb), static_cast<GLenum>(s.blendDstRgb),
            static_cast<GLenum>(s.blendSrcAlpha), static_cast<GLenum>(s.blendDstAlpha)
        );
        glBlendEquationSeparate(static_cast<GLenum>(s.blendEqRgb), static_cast<GLenum>(s.blendEqAlpha));
        glColorMask(s.colorMask[0], s.colorMask[1], s.colorMask[2], s.colorMask[3]);
        glPixelStorei(GL_UNPACK_ALIGNMENT, s.unpackAlignment);
        glPixelStorei(GL_PACK_ALIGNMENT, s.packAlignment);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, s.unpackRowLength);
        glPixelStorei(GL_UNPACK_SKIP_PIXELS, s.unpackSkipPixels);
        glPixelStorei(GL_UNPACK_SKIP_ROWS, s.unpackSkipRows);
    }

    static void setCleanHostDefaults() {
        safe_glBindProgramPipeline(0);
        glUseProgram(0);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        glDisable(GL_RASTERIZER_DISCARD);
        glDisable(GL_PRIMITIVE_RESTART_FIXED_INDEX);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_CULL_FACE);
        glDisable(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glPixelStorei(GL_PACK_ALIGNMENT, 4);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        glActiveTexture(GL_TEXTURE0);
        glBindSampler(0, 0);
        GLint drawFbo = 0;
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &drawFbo);
        if (drawFbo != 0) {
            const GLenum b = GL_COLOR_ATTACHMENT0;
            glDrawBuffers(1, &b);
        }
    }
};

GlesGuardContext g_glGuard;

// ----------------------------------------------------------------------------
// Vulkan -> GLES3 Offscreen FBO Bridge (supports GSDeviceVK & paraLLEl-GS)
// ----------------------------------------------------------------------------
struct IgruxaAHBDesc {
    uint32_t width;
    uint32_t height;
    uint32_t layers;
    uint32_t format;
    uint64_t usage;
    uint32_t stride;
    uint32_t rfu0;
    uint64_t rfu1;
};

constexpr uint32_t kAhbFormatRgba8888 = 1u;
constexpr uint64_t kAhbUsageGpuSampled = (1ULL << 8);
constexpr uint64_t kAhbUsageGpuColorOut = (1ULL << 9);
#ifndef EGL_NATIVE_BUFFER_ANDROID
#define EGL_NATIVE_BUFFER_ANDROID 0x3140
#endif
#ifndef EGL_IMAGE_PRESERVED_KHR
#define EGL_IMAGE_PRESERVED_KHR 0x30D2
#endif
#ifndef GL_TEXTURE_EXTERNAL_OES
#define GL_TEXTURE_EXTERNAL_OES 0x8D65
#endif

template <typename H>
inline uint64_t vk_handle_key(H handle) {
    if constexpr (std::is_pointer_v<H>) {
        return static_cast<uint64_t>(reinterpret_cast<uintptr_t>(handle));
    } else {
        return static_cast<uint64_t>(handle);
    }
}

struct VulkanBridge {
    bool active = false;
    bool initialized = false;
    void* vkLib = nullptr;
    void* androidLib = nullptr;

    PFN_vkGetInstanceProcAddr vkGetInstanceProcAddr = nullptr;
    PFN_vkGetDeviceProcAddr vkGetDeviceProcAddr = nullptr;
    PFN_vkCreateInstance vkCreateInstance = nullptr;
    PFN_vkDestroyInstance vkDestroyInstance = nullptr;
    PFN_vkEnumerateInstanceExtensionProperties vkEnumInstExt = nullptr;
    PFN_vkEnumeratePhysicalDevices vkEnumPhysDevs = nullptr;
    PFN_vkGetPhysicalDeviceProperties vkGetPhysProps = nullptr;
    PFN_vkGetPhysicalDeviceQueueFamilyProperties vkGetQueueFamProps = nullptr;
    PFN_vkGetPhysicalDeviceMemoryProperties vkGetMemProps = nullptr;
    PFN_vkEnumerateDeviceExtensionProperties vkEnumDevExt = nullptr;
    PFN_vkCreateDevice vkCreateDevice = nullptr;
    PFN_vkDestroyDevice vkDestroyDevice = nullptr;
    PFN_vkGetDeviceQueue vkGetDeviceQueue = nullptr;

    // Device procs
    PFN_vkCreateCommandPool vkCreateCommandPool = nullptr;
    PFN_vkDestroyCommandPool vkDestroyCommandPool = nullptr;
    PFN_vkAllocateCommandBuffers vkAllocateCommandBuffers = nullptr;
    PFN_vkBeginCommandBuffer vkBeginCommandBuffer = nullptr;
    PFN_vkEndCommandBuffer vkEndCommandBuffer = nullptr;
    PFN_vkResetCommandBuffer vkResetCommandBuffer = nullptr;
    PFN_vkCreateFence vkCreateFence = nullptr;
    PFN_vkDestroyFence vkDestroyFence = nullptr;
    PFN_vkWaitForFences vkWaitForFences = nullptr;
    PFN_vkResetFences vkResetFences = nullptr;
    PFN_vkQueueSubmit vkQueueSubmit = nullptr;
    PFN_vkDeviceWaitIdle vkDeviceWaitIdle = nullptr;
    PFN_vkCreateImage vkCreateImage = nullptr;
    PFN_vkDestroyImage vkDestroyImage = nullptr;
    PFN_vkGetImageMemoryRequirements vkGetImageMemoryRequirements = nullptr;
    PFN_vkAllocateMemory vkAllocateMemory = nullptr;
    PFN_vkFreeMemory vkFreeMemory = nullptr;
    PFN_vkBindImageMemory vkBindImageMemory = nullptr;
    PFN_vkCmdPipelineBarrier vkCmdPipelineBarrier = nullptr;
    PFN_vkCmdCopyImage vkCmdCopyImage = nullptr;
    PFN_vkCreateBuffer vkCreateBuffer = nullptr;
    PFN_vkDestroyBuffer vkDestroyBuffer = nullptr;
    PFN_vkGetBufferMemoryRequirements vkGetBufferMemoryRequirements = nullptr;
    PFN_vkBindBufferMemory vkBindBufferMemory = nullptr;
    PFN_vkMapMemory vkMapMemory = nullptr;
    PFN_vkUnmapMemory vkUnmapMemory = nullptr;
    PFN_vkCmdCopyImageToBuffer vkCmdCopyImageToBuffer = nullptr;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID vkGetAhbProps = nullptr;

    // AHB + EGLImage runtime symbols
    int (*ahbAllocate)(const IgruxaAHBDesc*, AHardwareBuffer**) = nullptr;
    void (*ahbRelease)(AHardwareBuffer*) = nullptr;
    EGLClientBuffer (*eglGetNativeClientBuffer)(const AHardwareBuffer*) = nullptr;
    EGLImageKHR (*eglCreateImageKHR)(EGLDisplay, EGLContext, EGLenum, EGLClientBuffer, const EGLint*) = nullptr;
    EGLBoolean (*eglDestroyImageKHR)(EGLDisplay, EGLImageKHR) = nullptr;
    void (*glEGLImageTargetTexture2DOES)(GLenum, GLeglImageOES) = nullptr;

    retro_hw_render_callback coreHwCb{};
    retro_hw_get_current_framebuffer_t hostGetCurrentFramebuffer = nullptr;

    bool hasNeg = false;
    retro_hw_render_context_negotiation_interface_vulkan neg{};

    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice gpu = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    uint32_t queueFamilyIndex = 0;
    VkPhysicalDeviceMemoryProperties memProps{};
    std::string gpuName;

    bool ahbExtEnabled = false;
    bool hasForeignExt = false;
    bool ahbRuntimeReady = false;
    bool ahbFailed = false;
    bool ahbUseExternalOes = false;
    VkImageLayout ahbVkLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    bool ahbReleasedToForeign = false;

    std::mutex queueMutex;
    retro_hw_render_interface_vulkan iface{};

    struct ImageMeta {
        uint32_t width = 0;
        uint32_t height = 0;
        VkFormat format = VK_FORMAT_UNDEFINED;
    };
    std::mutex imageMetaMutex;
    std::unordered_map<uint64_t, ImageMeta> imageMetas;
    PFN_vkCreateImage coreVkCreateImage = nullptr;
    PFN_vkDestroyImage coreVkDestroyImage = nullptr;

    // Presentation synchronization state
    uint32_t syncIndex = 0;
    bool hasSubmittedImage = false;
    bool blankFrame = false;
    VkImage srcImage = VK_NULL_HANDLE;
    VkImageLayout srcLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    VkFormat srcFormat = VK_FORMAT_R8G8B8A8_UNORM;
    uint32_t srcQueueFamily = VK_QUEUE_FAMILY_IGNORED;
    std::vector<VkSemaphore> waitSemaphores;
    std::vector<VkCommandBuffer> pendingCmds;
    VkSemaphore signalSemaphore = VK_NULL_HANDLE;

    // Transfer command pool/buffer/fence
    VkCommandPool cmdPool = VK_NULL_HANDLE;
    VkCommandBuffer cmdBuf = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;

    // Zero-copy AHB transfer target
    uint32_t ahbW = 0;
    uint32_t ahbH = 0;
    AHardwareBuffer* ahb = nullptr;
    VkImage ahbVkImage = VK_NULL_HANDLE;
    VkDeviceMemory ahbVkMem = VK_NULL_HANDLE;
    EGLImageKHR eglImage = EGL_NO_IMAGE_KHR;
    GLuint glAhbTex = 0;

    // Staging VkBuffer fallback
    VkBuffer stageBuf = VK_NULL_HANDLE;
    VkDeviceMemory stageMem = VK_NULL_HANDLE;
    VkDeviceSize stageBytes = 0;
    void* stageMapped = nullptr;
    GLuint glStageTex = 0;
    uint32_t glStageW = 0;
    uint32_t glStageH = 0;

    // GL quad drawing
    GLuint glProg2D = 0;
    GLuint glProgOes = 0;
    GLint glLocSwap2D = -1;
    GLint glLocTex2D = -1;
    GLint glLocSwapOes = -1;
    GLint glLocTexOes = -1;
    GLuint glVao = 0;
    GLuint glVbo = 0;
};

VulkanBridge g_vk;

VKAPI_ATTR VkResult VKAPI_CALL hooked_vkCreateImage(
    VkDevice device,
    const VkImageCreateInfo* pCreateInfo,
    const VkAllocationCallbacks* pAllocator,
    VkImage* pImage
) {
    if (!g_vk.coreVkCreateImage) return VK_ERROR_INITIALIZATION_FAILED;
    VkResult res = g_vk.coreVkCreateImage(device, pCreateInfo, pAllocator, pImage);
    if (res == VK_SUCCESS && pCreateInfo && pImage && *pImage != VK_NULL_HANDLE) {
        std::lock_guard<std::mutex> lk(g_vk.imageMetaMutex);
        g_vk.imageMetas[vk_handle_key(*pImage)] = {
            pCreateInfo->extent.width,
            pCreateInfo->extent.height,
            pCreateInfo->format
        };
    }
    return res;
}

VKAPI_ATTR void VKAPI_CALL hooked_vkDestroyImage(
    VkDevice device,
    VkImage image,
    const VkAllocationCallbacks* pAllocator
) {
    if (image != VK_NULL_HANDLE) {
        std::lock_guard<std::mutex> lk(g_vk.imageMetaMutex);
        g_vk.imageMetas.erase(vk_handle_key(image));
    }
    if (g_vk.coreVkDestroyImage) {
        g_vk.coreVkDestroyImage(device, image, pAllocator);
    }
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL hooked_vkGetDeviceProcAddr(VkDevice device, const char* pName) {
    if (pName && std::strcmp(pName, "vkCreateImage") == 0 && g_vk.coreVkCreateImage) {
        return reinterpret_cast<PFN_vkVoidFunction>(&hooked_vkCreateImage);
    }
    if (pName && std::strcmp(pName, "vkDestroyImage") == 0 && g_vk.coreVkDestroyImage) {
        return reinterpret_cast<PFN_vkVoidFunction>(&hooked_vkDestroyImage);
    }
    return g_vk.vkGetDeviceProcAddr ? g_vk.vkGetDeviceProcAddr(device, pName) : nullptr;
}

bool ensure_vulkan_loader() {
    if (g_vk.vkGetInstanceProcAddr) return true;
    if (!g_vk.vkLib) {
        g_vk.vkLib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    }
    if (!g_vk.vkLib) {
        LOGE("Vulkan unavailable: cannot dlopen libvulkan.so");
        return false;
    }
    g_vk.vkGetInstanceProcAddr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
        dlsym(g_vk.vkLib, "vkGetInstanceProcAddr")
    );
    if (!g_vk.vkGetInstanceProcAddr) {
        LOGE("Vulkan unavailable: vkGetInstanceProcAddr missing");
        return false;
    }
    g_vk.vkCreateInstance = reinterpret_cast<PFN_vkCreateInstance>(
        g_vk.vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkCreateInstance")
    );
    g_vk.vkEnumInstExt = reinterpret_cast<PFN_vkEnumerateInstanceExtensionProperties>(
        g_vk.vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceExtensionProperties")
    );
    return g_vk.vkCreateInstance != nullptr;
}

void init_ahb_egl_symbols() {
    if (g_vk.ahbRuntimeReady) return;
    if (!g_vk.androidLib) {
        g_vk.androidLib = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
    }
    if (g_vk.androidLib) {
        g_vk.ahbAllocate = reinterpret_cast<int (*)(const IgruxaAHBDesc*, AHardwareBuffer**)>(
            dlsym(g_vk.androidLib, "AHardwareBuffer_allocate")
        );
        g_vk.ahbRelease = reinterpret_cast<void (*)(AHardwareBuffer*)>(
            dlsym(g_vk.androidLib, "AHardwareBuffer_release")
        );
    }
    g_vk.eglGetNativeClientBuffer = reinterpret_cast<EGLClientBuffer (*)(const AHardwareBuffer*)>(
        eglGetProcAddress("eglGetNativeClientBufferANDROID")
    );
    g_vk.eglCreateImageKHR = reinterpret_cast<EGLImageKHR (*)(EGLDisplay, EGLContext, EGLenum, EGLClientBuffer, const EGLint*)>(
        eglGetProcAddress("eglCreateImageKHR")
    );
    g_vk.eglDestroyImageKHR = reinterpret_cast<EGLBoolean (*)(EGLDisplay, EGLImageKHR)>(
        eglGetProcAddress("eglDestroyImageKHR")
    );
    g_vk.glEGLImageTargetTexture2DOES = reinterpret_cast<void (*)(GLenum, GLeglImageOES)>(
        eglGetProcAddress("glEGLImageTargetTexture2DOES")
    );
    g_vk.ahbRuntimeReady = (
        g_vk.ahbAllocate != nullptr &&
        g_vk.ahbRelease != nullptr &&
        g_vk.eglGetNativeClientBuffer != nullptr &&
        g_vk.eglCreateImageKHR != nullptr &&
        g_vk.eglDestroyImageKHR != nullptr &&
        g_vk.glEGLImageTargetTexture2DOES != nullptr
    );
    LOGI("AHB EGL zero-copy symbols: ready=%d (alloc=%p eglBuf=%p eglImg=%p glTarget=%p)",
         g_vk.ahbRuntimeReady ? 1 : 0,
         reinterpret_cast<void*>(g_vk.ahbAllocate),
         reinterpret_cast<void*>(g_vk.eglGetNativeClientBuffer),
         reinterpret_cast<void*>(g_vk.eglCreateImageKHR),
         reinterpret_cast<void*>(g_vk.glEGLImageTargetTexture2DOES));
}

uint32_t vk_find_mem_type(uint32_t typeBits, VkMemoryPropertyFlags reqFlags) {
    for (uint32_t i = 0; i < g_vk.memProps.memoryTypeCount; ++i) {
        if ((typeBits & (1u << i)) && ((g_vk.memProps.memoryTypes[i].propertyFlags & reqFlags) == reqFlags)) {
            return i;
        }
    }
    return UINT32_MAX;
}

GLuint compile_gl_shader(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512]{};
        glGetShaderInfoLog(s, sizeof(log), nullptr, log);
        LOGE("GL bridge shader compile failed: %s", log);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

GLuint link_gl_program(const char* vsSrc, const char* fsSrc) {
    GLuint vs = compile_gl_shader(GL_VERTEX_SHADER, vsSrc);
    GLuint fs = compile_gl_shader(GL_FRAGMENT_SHADER, fsSrc);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return 0;
    }
    GLuint p = glCreateProgram();
    glAttachShader(p, vs);
    glAttachShader(p, fs);
    glLinkProgram(p);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[512]{};
        glGetProgramInfoLog(p, sizeof(log), nullptr, log);
        LOGE("GL bridge program link failed: %s", log);
        glDeleteProgram(p);
        return 0;
    }
    return p;
}

void vk_bridge_init_gl() {
    static const char* kVsSrc =
        "#version 300 es\n"
        "layout(location=0) in vec2 aPos;\n"
        "layout(location=1) in vec2 aUv;\n"
        "out vec2 vUv;\n"
        "void main() {\n"
        "    vUv = aUv;\n"
        "    gl_Position = vec4(aPos, 0.0, 1.0);\n"
        "}\n";

    static const char* kFs2DSrc =
        "#version 300 es\n"
        "precision mediump float;\n"
        "uniform sampler2D uTex;\n"
        "uniform int uSwapRB;\n"
        "in vec2 vUv;\n"
        "out vec4 fragColor;\n"
        "void main() {\n"
        "    vec4 c = texture(uTex, vUv);\n"
        "    if (uSwapRB != 0) c = c.bgra;\n"
        "    fragColor = vec4(c.rgb, 1.0);\n"
        "}\n";

    static const char* kFsOesSrc =
        "#version 300 es\n"
        "#extension GL_OES_EGL_image_external_essl3 : require\n"
        "precision mediump float;\n"
        "uniform samplerExternalOES uTex;\n"
        "uniform int uSwapRB;\n"
        "in vec2 vUv;\n"
        "out vec4 fragColor;\n"
        "void main() {\n"
        "    vec4 c = texture(uTex, vUv);\n"
        "    if (uSwapRB != 0) c = c.bgra;\n"
        "    fragColor = vec4(c.rgb, 1.0);\n"
        "}\n";

    if (!g_vk.glProg2D) {
        g_vk.glProg2D = link_gl_program(kVsSrc, kFs2DSrc);
        if (g_vk.glProg2D) {
            g_vk.glLocTex2D = glGetUniformLocation(g_vk.glProg2D, "uTex");
            g_vk.glLocSwap2D = glGetUniformLocation(g_vk.glProg2D, "uSwapRB");
        }
    }
    if (!g_vk.glProgOes) {
        g_vk.glProgOes = link_gl_program(kVsSrc, kFsOesSrc);
        if (g_vk.glProgOes) {
            g_vk.glLocTexOes = glGetUniformLocation(g_vk.glProgOes, "uTex");
            g_vk.glLocSwapOes = glGetUniformLocation(g_vk.glProgOes, "uSwapRB");
        }
    }
    if (!g_vk.glVao) {
        static const float kQuad[16] = {
            -1.0f, -1.0f, 0.0f, 0.0f,
             1.0f, -1.0f, 1.0f, 0.0f,
            -1.0f,  1.0f, 0.0f, 1.0f,
             1.0f,  1.0f, 1.0f, 1.0f
        };
        glGenVertexArrays(1, &g_vk.glVao);
        glGenBuffers(1, &g_vk.glVbo);
        glBindVertexArray(g_vk.glVao);
        glBindBuffer(GL_ARRAY_BUFFER, g_vk.glVbo);
        glBufferData(GL_ARRAY_BUFFER, sizeof(kQuad), kQuad, GL_STATIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), reinterpret_cast<void*>(0));
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), reinterpret_cast<void*>(2 * sizeof(float)));
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
    }
}

void vk_bridge_release_ahb() {
    if (g_vk.glAhbTex) {
        if (eglGetCurrentContext() != EGL_NO_CONTEXT) {
            glFinish();
            glDeleteTextures(1, &g_vk.glAhbTex);
        }
        g_vk.glAhbTex = 0;
    }
    if (g_vk.eglImage != EGL_NO_IMAGE_KHR && g_vk.eglDestroyImageKHR) {
        EGLDisplay dpy = eglGetCurrentDisplay();
        if (dpy != EGL_NO_DISPLAY) g_vk.eglDestroyImageKHR(dpy, g_vk.eglImage);
        g_vk.eglImage = EGL_NO_IMAGE_KHR;
    }
    if (g_vk.device != VK_NULL_HANDLE) {
        if (g_vk.vkDeviceWaitIdle) g_vk.vkDeviceWaitIdle(g_vk.device);
        if (g_vk.ahbVkImage != VK_NULL_HANDLE && g_vk.vkDestroyImage) {
            g_vk.vkDestroyImage(g_vk.device, g_vk.ahbVkImage, nullptr);
            g_vk.ahbVkImage = VK_NULL_HANDLE;
        }
        if (g_vk.ahbVkMem != VK_NULL_HANDLE && g_vk.vkFreeMemory) {
            g_vk.vkFreeMemory(g_vk.device, g_vk.ahbVkMem, nullptr);
            g_vk.ahbVkMem = VK_NULL_HANDLE;
        }
    }
    if (g_vk.ahb && g_vk.ahbRelease) {
        g_vk.ahbRelease(g_vk.ahb);
        g_vk.ahb = nullptr;
    }
    g_vk.ahbW = 0;
    g_vk.ahbH = 0;
    g_vk.ahbVkLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    g_vk.ahbReleasedToForeign = false;
}

void vk_bridge_release_stage() {
    if (g_vk.glStageTex) {
        if (eglGetCurrentContext() != EGL_NO_CONTEXT) glDeleteTextures(1, &g_vk.glStageTex);
        g_vk.glStageTex = 0;
    }
    if (g_vk.device != VK_NULL_HANDLE) {
        if (g_vk.stageMapped && g_vk.stageMem != VK_NULL_HANDLE && g_vk.vkUnmapMemory) {
            g_vk.vkUnmapMemory(g_vk.device, g_vk.stageMem);
            g_vk.stageMapped = nullptr;
        }
        if (g_vk.stageBuf != VK_NULL_HANDLE && g_vk.vkDestroyBuffer) {
            g_vk.vkDestroyBuffer(g_vk.device, g_vk.stageBuf, nullptr);
            g_vk.stageBuf = VK_NULL_HANDLE;
        }
        if (g_vk.stageMem != VK_NULL_HANDLE && g_vk.vkFreeMemory) {
            g_vk.vkFreeMemory(g_vk.device, g_vk.stageMem, nullptr);
            g_vk.stageMem = VK_NULL_HANDLE;
        }
    }
    g_vk.stageBytes = 0;
    g_vk.glStageW = 0;
    g_vk.glStageH = 0;
}

void vk_bridge_teardown_gl_and_xfer() {
    if (g_vk.device != VK_NULL_HANDLE && g_vk.vkDeviceWaitIdle) {
        g_vk.vkDeviceWaitIdle(g_vk.device);
    }
    vk_bridge_release_ahb();
    vk_bridge_release_stage();
    if (eglGetCurrentContext() != EGL_NO_CONTEXT) {
        if (g_vk.glProg2D) glDeleteProgram(g_vk.glProg2D);
        if (g_vk.glProgOes) glDeleteProgram(g_vk.glProgOes);
        if (g_vk.glVao) glDeleteVertexArrays(1, &g_vk.glVao);
        if (g_vk.glVbo) glDeleteBuffers(1, &g_vk.glVbo);
    }
    g_vk.glProg2D = 0;
    g_vk.glProgOes = 0;
    g_vk.glVao = 0;
    g_vk.glVbo = 0;
    if (g_vk.device != VK_NULL_HANDLE) {
        if (g_vk.fence != VK_NULL_HANDLE && g_vk.vkDestroyFence) {
            g_vk.vkDestroyFence(g_vk.device, g_vk.fence, nullptr);
            g_vk.fence = VK_NULL_HANDLE;
        }
        if (g_vk.cmdPool != VK_NULL_HANDLE && g_vk.vkDestroyCommandPool) {
            g_vk.vkDestroyCommandPool(g_vk.device, g_vk.cmdPool, nullptr);
            g_vk.cmdPool = VK_NULL_HANDLE;
            g_vk.cmdBuf = VK_NULL_HANDLE;
        }
    }
}

bool vk_bridge_ensure_ahb_target(uint32_t w, uint32_t h) {
    if (!g_vk.ahbExtEnabled || !g_vk.ahbRuntimeReady || g_vk.ahbFailed || !g_vk.vkGetAhbProps) {
        return false;
    }
    if (g_vk.ahb && g_vk.ahbW == w && g_vk.ahbH == h && g_vk.ahbVkImage != VK_NULL_HANDLE && g_vk.glAhbTex) {
        return true;
    }
    vk_bridge_release_ahb();

    IgruxaAHBDesc desc{};
    desc.width = w;
    desc.height = h;
    desc.layers = 1;
    desc.format = kAhbFormatRgba8888;
    desc.usage = kAhbUsageGpuSampled;
    if (g_vk.ahbAllocate(&desc, &g_vk.ahb) != 0 || !g_vk.ahb) {
        desc.usage = kAhbUsageGpuSampled | kAhbUsageGpuColorOut;
        if (g_vk.ahbAllocate(&desc, &g_vk.ahb) != 0 || !g_vk.ahb) {
            LOGE("AHardwareBuffer_allocate(%ux%u) failed; switching to VkBuffer fallback", w, h);
            g_vk.ahbFailed = true;
            return false;
        }
    }

    VkAndroidHardwareBufferPropertiesANDROID ahbProps{};
    ahbProps.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID;
    if (g_vk.vkGetAhbProps(g_vk.device, g_vk.ahb, &ahbProps) != VK_SUCCESS) {
        LOGE("vkGetAndroidHardwareBufferPropertiesANDROID failed; switching to VkBuffer fallback");
        vk_bridge_release_ahb();
        g_vk.ahbFailed = true;
        return false;
    }

    VkExternalMemoryImageCreateInfo extImgInfo{};
    extImgInfo.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO;
    extImgInfo.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;

    VkImageCreateInfo imgCi{};
    imgCi.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
    imgCi.pNext = &extImgInfo;
    imgCi.imageType = VK_IMAGE_TYPE_2D;
    imgCi.format = VK_FORMAT_R8G8B8A8_UNORM;
    imgCi.extent = {w, h, 1};
    imgCi.mipLevels = 1;
    imgCi.arrayLayers = 1;
    imgCi.samples = VK_SAMPLE_COUNT_1_BIT;
    imgCi.tiling = VK_IMAGE_TILING_OPTIMAL;
    imgCi.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    imgCi.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    imgCi.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;

    if (g_vk.vkCreateImage(g_vk.device, &imgCi, nullptr, &g_vk.ahbVkImage) != VK_SUCCESS) {
        LOGE("vkCreateImage(AHB) failed; switching to VkBuffer fallback");
        vk_bridge_release_ahb();
        g_vk.ahbFailed = true;
        return false;
    }

    uint32_t memType = vk_find_mem_type(ahbProps.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (memType == UINT32_MAX) memType = vk_find_mem_type(ahbProps.memoryTypeBits, 0);
    if (memType == UINT32_MAX) {
        LOGE("No compatible memory type for AHB import; switching to VkBuffer fallback");
        vk_bridge_release_ahb();
        g_vk.ahbFailed = true;
        return false;
    }

    VkImportAndroidHardwareBufferInfoANDROID importInfo{};
    importInfo.sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID;
    importInfo.buffer = g_vk.ahb;

    VkMemoryDedicatedAllocateInfo dedInfo{};
    dedInfo.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO;
    dedInfo.pNext = &importInfo;
    dedInfo.image = g_vk.ahbVkImage;

    VkMemoryAllocateInfo allocInfo{};
    allocInfo.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    allocInfo.pNext = &dedInfo;
    allocInfo.allocationSize = ahbProps.allocationSize;
    allocInfo.memoryTypeIndex = memType;

    if (g_vk.vkAllocateMemory(g_vk.device, &allocInfo, nullptr, &g_vk.ahbVkMem) != VK_SUCCESS ||
        g_vk.vkBindImageMemory(g_vk.device, g_vk.ahbVkImage, g_vk.ahbVkMem, 0) != VK_SUCCESS) {
        LOGE("vkAllocateMemory/BindImageMemory(AHB) failed; switching to VkBuffer fallback");
        vk_bridge_release_ahb();
        g_vk.ahbFailed = true;
        return false;
    }

    EGLDisplay dpy = eglGetCurrentDisplay();
    EGLClientBuffer clientBuf = g_vk.eglGetNativeClientBuffer(g_vk.ahb);
    if (dpy == EGL_NO_DISPLAY || !clientBuf) {
        vk_bridge_release_ahb();
        g_vk.ahbFailed = true;
        return false;
    }
    const EGLint attrs[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    g_vk.eglImage = g_vk.eglCreateImageKHR(dpy, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, clientBuf, attrs);
    if (g_vk.eglImage == EGL_NO_IMAGE_KHR) {
        LOGE("eglCreateImageKHR(AHB) failed; switching to VkBuffer fallback");
        vk_bridge_release_ahb();
        g_vk.ahbFailed = true;
        return false;
    }

    while (glGetError() != GL_NO_ERROR) {}
    glGenTextures(1, &g_vk.glAhbTex);
    g_vk.ahbUseExternalOes = false;
    glActiveTexture(GL_TEXTURE0);
    // Prefer GL_TEXTURE_EXTERNAL_OES first: handles Adreno/Mali UBWC external memory tiling without black frames
    if (g_vk.glProgOes) {
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, g_vk.glAhbTex);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        g_vk.glEGLImageTargetTexture2DOES(GL_TEXTURE_EXTERNAL_OES, static_cast<GLeglImageOES>(g_vk.eglImage));
        if (glGetError() == GL_NO_ERROR) {
            g_vk.ahbUseExternalOes = true;
        }
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
    }
    if (!g_vk.ahbUseExternalOes) {
        while (glGetError() != GL_NO_ERROR) {}
        glBindTexture(GL_TEXTURE_2D, g_vk.glAhbTex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        g_vk.glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, static_cast<GLeglImageOES>(g_vk.eglImage));
        const bool ok2d = (glGetError() == GL_NO_ERROR);
        glBindTexture(GL_TEXTURE_2D, 0);
        if (!ok2d) {
            LOGE("glEGLImageTargetTexture2DOES failed; switching to VkBuffer fallback");
            vk_bridge_release_ahb();
            g_vk.ahbFailed = true;
            return false;
        }
    }

    g_vk.ahbW = w;
    g_vk.ahbH = h;
    g_vk.ahbVkLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    g_vk.ahbReleasedToForeign = false;
    g_perf.ahbZeroCopy.store(true, std::memory_order_relaxed);
    set_renderer_label("VK/AHB (" + g_vk.gpuName + ")");
    LOGI("Zero-copy Vulkan->AHB->GLES3 bridge ready (%ux%u, oes=%d, foreign=%d)",
         w, h, g_vk.ahbUseExternalOes ? 1 : 0, g_vk.hasForeignExt ? 1 : 0);
    return true;
}

bool vk_bridge_ensure_stage_target(uint32_t w, uint32_t h) {
    const VkDeviceSize needed = static_cast<VkDeviceSize>(w) * static_cast<VkDeviceSize>(h) * 4ULL;
    if (g_vk.stageBuf == VK_NULL_HANDLE || needed > g_vk.stageBytes) {
        vk_bridge_release_stage();
        VkBufferCreateInfo bci{};
        bci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
        bci.size = needed;
        bci.usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        if (g_vk.vkCreateBuffer(g_vk.device, &bci, nullptr, &g_vk.stageBuf) != VK_SUCCESS) {
            return false;
        }
        VkMemoryRequirements mr{};
        g_vk.vkGetBufferMemoryRequirements(g_vk.device, g_vk.stageBuf, &mr);
        uint32_t mt = vk_find_mem_type(mr.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        if (mt == UINT32_MAX) mt = vk_find_mem_type(mr.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT);
        if (mt == UINT32_MAX) return false;

        VkMemoryAllocateInfo mai{};
        mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
        mai.allocationSize = mr.size;
        mai.memoryTypeIndex = mt;
        if (g_vk.vkAllocateMemory(g_vk.device, &mai, nullptr, &g_vk.stageMem) != VK_SUCCESS ||
            g_vk.vkBindBufferMemory(g_vk.device, g_vk.stageBuf, g_vk.stageMem, 0) != VK_SUCCESS ||
            g_vk.vkMapMemory(g_vk.device, g_vk.stageMem, 0, mr.size, 0, &g_vk.stageMapped) != VK_SUCCESS) {
            vk_bridge_release_stage();
            return false;
        }
        g_vk.stageBytes = needed;
    }
    if (!g_vk.glStageTex || g_vk.glStageW != w || g_vk.glStageH != h) {
        if (!g_vk.glStageTex) glGenTextures(1, &g_vk.glStageTex);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, g_vk.glStageTex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, static_cast<GLsizei>(w), static_cast<GLsizei>(h), 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glBindTexture(GL_TEXTURE_2D, 0);
        g_vk.glStageW = w;
        g_vk.glStageH = h;
    }
    return g_vk.stageMapped != nullptr && g_vk.glStageTex != 0;
}

void query_fbo_dimensions(GLuint fbo, uint32_t fallbackW, uint32_t fallbackH, uint32_t& outW, uint32_t& outH) {
    outW = fallbackW;
    outH = fallbackH;
    if (fbo == 0) return;
    GLint attType = GL_NONE;
    GLint attName = 0;
    glGetFramebufferAttachmentParameteriv(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE, &attType);
    glGetFramebufferAttachmentParameteriv(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME, &attName);
    if (attName == 0) return;
    if (attType == GL_TEXTURE) {
        GLint prevTex = 0;
        GLint tw = 0;
        GLint th = 0;
        glGetIntegerv(GL_TEXTURE_BINDING_2D, &prevTex);
        glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(attName));
        if (safe_glGetTexLevelParameteriv(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH, &tw)) {
            safe_glGetTexLevelParameteriv(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT, &th);
        }
        glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(prevTex));
        if (tw > 0 && th > 0) {
            outW = static_cast<uint32_t>(tw);
            outH = static_cast<uint32_t>(th);
        }
    } else if (attType == GL_RENDERBUFFER) {
        GLint prevRb = 0;
        GLint rw = 0;
        GLint rh = 0;
        glGetIntegerv(GL_RENDERBUFFER_BINDING, &prevRb);
        glBindRenderbuffer(GL_RENDERBUFFER, static_cast<GLuint>(attName));
        glGetRenderbufferParameteriv(GL_RENDERBUFFER, GL_RENDERBUFFER_WIDTH, &rw);
        glGetRenderbufferParameteriv(GL_RENDERBUFFER, GL_RENDERBUFFER_HEIGHT, &rh);
        glBindRenderbuffer(GL_RENDERBUFFER, static_cast<GLuint>(prevRb));
        if (rw > 0 && rh > 0) {
            outW = static_cast<uint32_t>(rw);
            outH = static_cast<uint32_t>(rh);
        }
    }
}

void vk_bridge_draw_quad(GLuint texId, bool useOes, int swapRB, uint32_t w, uint32_t h) {
    GLint fbo = 0;
    if (g_vk.hostGetCurrentFramebuffer) {
        fbo = static_cast<GLint>(g_vk.hostGetCurrentFramebuffer());
    }
    glBindFramebuffer(GL_FRAMEBUFFER, static_cast<GLuint>(fbo));
    if (fbo != 0) {
        const GLenum b = GL_COLOR_ATTACHMENT0;
        glDrawBuffers(1, &b);
    }
    uint32_t vpW = w;
    uint32_t vpH = h;
    query_fbo_dimensions(static_cast<GLuint>(fbo), w, h, vpW, vpH);
    glViewport(0, 0, static_cast<GLsizei>(vpW), static_cast<GLsizei>(vpH));
    safe_glBindProgramPipeline(0);
    glDisable(GL_RASTERIZER_DISCARD);
    glDisable(GL_PRIMITIVE_RESTART_FIXED_INDEX);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_BLEND);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);

    const GLuint prog = useOes ? g_vk.glProgOes : g_vk.glProg2D;
    const GLint locTex = useOes ? g_vk.glLocTexOes : g_vk.glLocTex2D;
    const GLint locSwap = useOes ? g_vk.glLocSwapOes : g_vk.glLocSwap2D;
    const GLenum target = useOes ? GL_TEXTURE_EXTERNAL_OES : GL_TEXTURE_2D;

    glUseProgram(prog);
    glActiveTexture(GL_TEXTURE0);
    glBindSampler(0, 0);
    glBindTexture(target, texId);
    if (locTex >= 0) glUniform1i(locTex, 0);
    if (locSwap >= 0) glUniform1i(locSwap, swapRB);

    glBindVertexArray(g_vk.glVao);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
    glBindTexture(target, 0);
    glUseProgram(0);
    glFlush();
}

void vk_bridge_draw_blank(uint32_t w, uint32_t h) {
    GLint fbo = g_vk.hostGetCurrentFramebuffer ? static_cast<GLint>(g_vk.hostGetCurrentFramebuffer()) : 0;
    glBindFramebuffer(GL_FRAMEBUFFER, static_cast<GLuint>(fbo));
    uint32_t vpW = w;
    uint32_t vpH = h;
    query_fbo_dimensions(static_cast<GLuint>(fbo), w, h, vpW, vpH);
    glViewport(0, 0, static_cast<GLsizei>(vpW), static_cast<GLsizei>(vpH));
    glDisable(GL_SCISSOR_TEST);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);
}

struct VkPreparedFrame {
    bool ready = false;
    bool isBlank = false;
    bool useOes = false;
    int swapRB = 0;
    GLuint texId = 0;
    uint32_t copyW = 0;
    uint32_t copyH = 0;
};

VkPreparedFrame vk_bridge_prepare_frame(uint32_t width, uint32_t height) {
    VkPreparedFrame out{};
    if (!g_vk.initialized || g_vk.device == VK_NULL_HANDLE) return out;

    // Submit any command buffers queued by the core
    if (!g_vk.pendingCmds.empty()) {
        std::vector<VkPipelineStageFlags> stages(g_vk.waitSemaphores.size(), VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
        VkSubmitInfo si{};
        si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        si.waitSemaphoreCount = static_cast<uint32_t>(g_vk.waitSemaphores.size());
        si.pWaitSemaphores = g_vk.waitSemaphores.empty() ? nullptr : g_vk.waitSemaphores.data();
        si.pWaitDstStageMask = stages.empty() ? nullptr : stages.data();
        si.commandBufferCount = static_cast<uint32_t>(g_vk.pendingCmds.size());
        si.pCommandBuffers = g_vk.pendingCmds.data();
        {
            std::lock_guard<std::mutex> qlk(g_vk.queueMutex);
            g_vk.vkQueueSubmit(g_vk.queue, 1, &si, VK_NULL_HANDLE);
        }
        g_vk.pendingCmds.clear();
        g_vk.waitSemaphores.clear();
    }

    if (g_vk.blankFrame || !g_vk.hasSubmittedImage || g_vk.srcImage == VK_NULL_HANDLE || width == 0 || height == 0) {
        if (g_vk.signalSemaphore != VK_NULL_HANDLE) {
            VkSubmitInfo ssi{};
            ssi.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
            ssi.signalSemaphoreCount = 1;
            ssi.pSignalSemaphores = &g_vk.signalSemaphore;
            std::lock_guard<std::mutex> qlk(g_vk.queueMutex);
            g_vk.vkQueueSubmit(g_vk.queue, 1, &ssi, VK_NULL_HANDLE);
            g_vk.signalSemaphore = VK_NULL_HANDLE;
        }
        g_vk.syncIndex ^= 1u;
        out.ready = true;
        out.isBlank = true;
        return out;
    }

    uint32_t copyW = width;
    uint32_t copyH = height;
    {
        std::lock_guard<std::mutex> lk(g_vk.imageMetaMutex);
        auto it = g_vk.imageMetas.find(vk_handle_key(g_vk.srcImage));
        if (it != g_vk.imageMetas.end() && it->second.width > 0 && it->second.height > 0) {
            copyW = std::min(width, it->second.width);
            copyH = std::min(height, it->second.height);
        }
    }

    const bool useAhb = vk_bridge_ensure_ahb_target(copyW, copyH);
    const bool useStage = !useAhb && vk_bridge_ensure_stage_target(copyW, copyH);
    if (!useAhb && !useStage) return out;

    g_vk.vkResetFences(g_vk.device, 1, &g_vk.fence);
    g_vk.vkResetCommandBuffer(g_vk.cmdBuf, 0);

    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    g_vk.vkBeginCommandBuffer(g_vk.cmdBuf, &bi);

    const bool keepGeneral = (g_vk.srcLayout == VK_IMAGE_LAYOUT_GENERAL);
    const bool needOwnXfer = (g_vk.srcQueueFamily != VK_QUEUE_FAMILY_IGNORED && g_vk.srcQueueFamily != g_vk.queueFamilyIndex);

    if (!keepGeneral || needOwnXfer) {
        VkImageMemoryBarrier b{};
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        b.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        b.oldLayout = g_vk.srcLayout;
        b.newLayout = keepGeneral ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        b.srcQueueFamilyIndex = needOwnXfer ? g_vk.srcQueueFamily : VK_QUEUE_FAMILY_IGNORED;
        b.dstQueueFamilyIndex = needOwnXfer ? g_vk.queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED;
        b.image = g_vk.srcImage;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        g_vk.vkCmdPipelineBarrier(
            g_vk.cmdBuf,
            VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
            VK_PIPELINE_STAGE_TRANSFER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &b
        );
    }

    if (useAhb) {
        VkImageMemoryBarrier ahbPre{};
        ahbPre.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        ahbPre.srcAccessMask = 0;
        ahbPre.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        ahbPre.oldLayout = g_vk.ahbVkLayout;
        ahbPre.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        ahbPre.srcQueueFamilyIndex = (g_vk.ahbReleasedToForeign && g_vk.hasForeignExt)
            ? VK_QUEUE_FAMILY_FOREIGN_EXT : VK_QUEUE_FAMILY_IGNORED;
        ahbPre.dstQueueFamilyIndex = (g_vk.ahbReleasedToForeign && g_vk.hasForeignExt)
            ? g_vk.queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED;
        ahbPre.image = g_vk.ahbVkImage;
        ahbPre.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        g_vk.vkCmdPipelineBarrier(
            g_vk.cmdBuf,
            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
            VK_PIPELINE_STAGE_TRANSFER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &ahbPre
        );

        VkImageCopy region{};
        region.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.extent = {copyW, copyH, 1};
        g_vk.vkCmdCopyImage(
            g_vk.cmdBuf,
            g_vk.srcImage,
            keepGeneral ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            g_vk.ahbVkImage,
            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            1, &region
        );

        VkImageMemoryBarrier ahbPost{};
        ahbPost.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        ahbPost.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        ahbPost.dstAccessMask = g_vk.hasForeignExt ? 0 : VK_ACCESS_SHADER_READ_BIT;
        ahbPost.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        ahbPost.newLayout = VK_IMAGE_LAYOUT_GENERAL;
        ahbPost.srcQueueFamilyIndex = g_vk.hasForeignExt ? g_vk.queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED;
        ahbPost.dstQueueFamilyIndex = g_vk.hasForeignExt ? VK_QUEUE_FAMILY_FOREIGN_EXT : VK_QUEUE_FAMILY_IGNORED;
        ahbPost.image = g_vk.ahbVkImage;
        ahbPost.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        g_vk.vkCmdPipelineBarrier(
            g_vk.cmdBuf,
            VK_PIPELINE_STAGE_TRANSFER_BIT,
            VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
            0, 0, nullptr, 0, nullptr, 1, &ahbPost
        );
        g_vk.ahbVkLayout = VK_IMAGE_LAYOUT_GENERAL;
        g_vk.ahbReleasedToForeign = g_vk.hasForeignExt;
    } else {
        VkBufferImageCopy reg{};
        reg.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        reg.imageExtent = {copyW, copyH, 1};
        g_vk.vkCmdCopyImageToBuffer(
            g_vk.cmdBuf,
            g_vk.srcImage,
            keepGeneral ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            g_vk.stageBuf,
            1, &reg
        );
    }

    if (!keepGeneral || needOwnXfer) {
        VkImageMemoryBarrier b{};
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        b.oldLayout = keepGeneral ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        b.newLayout = g_vk.srcLayout;
        b.srcQueueFamilyIndex = needOwnXfer ? g_vk.queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED;
        b.dstQueueFamilyIndex = needOwnXfer ? g_vk.srcQueueFamily : VK_QUEUE_FAMILY_IGNORED;
        b.image = g_vk.srcImage;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        g_vk.vkCmdPipelineBarrier(
            g_vk.cmdBuf,
            VK_PIPELINE_STAGE_TRANSFER_BIT,
            VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
            0, 0, nullptr, 0, nullptr, 1, &b
        );
    }

    g_vk.vkEndCommandBuffer(g_vk.cmdBuf);

    std::vector<VkPipelineStageFlags> stages(g_vk.waitSemaphores.size(), VK_PIPELINE_STAGE_TRANSFER_BIT);
    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.waitSemaphoreCount = static_cast<uint32_t>(g_vk.waitSemaphores.size());
    si.pWaitSemaphores = g_vk.waitSemaphores.empty() ? nullptr : g_vk.waitSemaphores.data();
    si.pWaitDstStageMask = stages.empty() ? nullptr : stages.data();
    si.commandBufferCount = 1;
    si.pCommandBuffers = &g_vk.cmdBuf;
    if (g_vk.signalSemaphore != VK_NULL_HANDLE) {
        si.signalSemaphoreCount = 1;
        si.pSignalSemaphores = &g_vk.signalSemaphore;
    }

    {
        std::lock_guard<std::mutex> qlk(g_vk.queueMutex);
        g_vk.vkQueueSubmit(g_vk.queue, 1, &si, g_vk.fence);
    }
    g_vk.waitSemaphores.clear();
    g_vk.signalSemaphore = VK_NULL_HANDLE;
    g_vk.vkWaitForFences(g_vk.device, 1, &g_vk.fence, VK_TRUE, UINT64_MAX);
    g_vk.syncIndex ^= 1u;

    const int swapRB = (g_vk.srcFormat == VK_FORMAT_B8G8R8A8_UNORM || g_vk.srcFormat == VK_FORMAT_B8G8R8A8_SRGB) ? 1 : 0;
    out.ready = true;
    out.isBlank = false;
    out.swapRB = swapRB;
    out.copyW = copyW;
    out.copyH = copyH;
    if (useAhb) {
        out.texId = g_vk.glAhbTex;
        out.useOes = g_vk.ahbUseExternalOes;
    } else {
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, g_vk.glStageTex);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, static_cast<GLsizei>(copyW), static_cast<GLsizei>(copyH),
                        GL_RGBA, GL_UNSIGNED_BYTE, g_vk.stageMapped);
        glBindTexture(GL_TEXTURE_2D, 0);
        out.texId = g_vk.glStageTex;
        out.useOes = false;
    }
    return out;
}

void vk_iface_set_image(
    void* /*handle*/,
    const struct retro_vulkan_image* image,
    uint32_t num_semaphores,
    const VkSemaphore* semaphores,
    uint32_t src_queue_family
) {
    if (!image) {
        g_vk.blankFrame = true;
        g_vk.hasSubmittedImage = false;
        g_vk.srcImage = VK_NULL_HANDLE;
        g_vk.waitSemaphores.clear();
        return;
    }
    g_vk.blankFrame = false;
    g_vk.hasSubmittedImage = true;
    g_vk.srcImage = image->create_info.image;
    g_vk.srcLayout = image->image_layout;
    g_vk.srcFormat = image->create_info.format;
    g_vk.srcQueueFamily = src_queue_family;
    g_vk.waitSemaphores.clear();
    if (num_semaphores > 0 && semaphores) {
        g_vk.waitSemaphores.assign(semaphores, semaphores + num_semaphores);
    }
}

uint32_t vk_iface_get_sync_index(void* /*handle*/) {
    return g_vk.syncIndex;
}

uint32_t vk_iface_get_sync_index_mask(void* /*handle*/) {
    return 0x3u;
}

void vk_iface_set_command_buffers(void* /*handle*/, uint32_t num_cmd, const VkCommandBuffer* cmd) {
    if (num_cmd > 0 && cmd) {
        g_vk.pendingCmds.insert(g_vk.pendingCmds.end(), cmd, cmd + num_cmd);
    }
}

void vk_iface_wait_sync_index(void* /*handle*/) {
    // Copy and fence wait complete synchronously inside vk_bridge_present_frame().
}

void vk_iface_lock_queue(void* /*handle*/) {
    g_vk.queueMutex.lock();
}

void vk_iface_unlock_queue(void* /*handle*/) {
    g_vk.queueMutex.unlock();
}

void vk_iface_set_signal_semaphore(void* /*handle*/, VkSemaphore semaphore) {
    g_vk.signalSemaphore = semaphore;
}

VkInstance vk_bridge_create_instance_wrapper(void* /*opaque*/, const VkInstanceCreateInfo* createInfo) {
    if (!createInfo || !g_vk.vkCreateInstance) return VK_NULL_HANDLE;
    VkInstance inst = VK_NULL_HANDLE;
    VkResult r = g_vk.vkCreateInstance(createInfo, nullptr, &inst);
    if (r != VK_SUCCESS) {
        LOGE("vkCreateInstance wrapper failed: %d", static_cast<int>(r));
        return VK_NULL_HANDLE;
    }
    return inst;
}

VkDevice vk_bridge_create_device_wrapper(
    VkPhysicalDevice gpu,
    void* /*opaque*/,
    const VkDeviceCreateInfo* pCreateInfo
) {
    if (!pCreateInfo || !g_vk.vkCreateDevice || !g_vk.vkEnumDevExt) return VK_NULL_HANDLE;
    g_vk.ahbExtEnabled = false;
    g_vk.hasForeignExt = false;

    uint32_t propCount = 0;
    std::vector<VkExtensionProperties> avail;
    if (g_vk.vkEnumDevExt(gpu, nullptr, &propCount, nullptr) == VK_SUCCESS && propCount > 0) {
        avail.resize(propCount);
        g_vk.vkEnumDevExt(gpu, nullptr, &propCount, avail.data());
    }
    auto hasAvailExt = [&](const char* name) {
        for (const auto& p : avail) {
            if (std::strcmp(p.extensionName, name) == 0) return true;
        }
        return false;
    };

    const bool canAhb =
        g_vk.ahbRuntimeReady &&
        hasAvailExt(VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);

    if (canAhb) {
        std::vector<const char*> exts;
        for (uint32_t i = 0; i < pCreateInfo->enabledExtensionCount; ++i) {
            exts.push_back(pCreateInfo->ppEnabledExtensionNames[i]);
        }
        auto addIfAvail = [&](const char* name) {
            if (!hasAvailExt(name)) return;
            for (const char* e : exts) {
                if (std::strcmp(e, name) == 0) return;
            }
            exts.push_back(name);
        };
        addIfAvail("VK_KHR_maintenance1");
        addIfAvail("VK_KHR_get_memory_requirements2");
        addIfAvail("VK_KHR_dedicated_allocation");
        addIfAvail("VK_KHR_external_memory");
        addIfAvail("VK_KHR_sampler_ycbcr_conversion");
        addIfAvail("VK_EXT_queue_family_foreign");
        addIfAvail(VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);

        VkDeviceCreateInfo modded = *pCreateInfo;
        modded.enabledExtensionCount = static_cast<uint32_t>(exts.size());
        modded.ppEnabledExtensionNames = exts.data();

        VkDevice dev = VK_NULL_HANDLE;
        if (g_vk.vkCreateDevice(gpu, &modded, nullptr, &dev) == VK_SUCCESS && dev != VK_NULL_HANDLE) {
            g_vk.ahbExtEnabled = true;
            g_vk.hasForeignExt = hasAvailExt("VK_EXT_queue_family_foreign");
            return dev;
        }
    }

    VkDevice dev = VK_NULL_HANDLE;
    VkResult r = g_vk.vkCreateDevice(gpu, pCreateInfo, nullptr, &dev);
    if (r != VK_SUCCESS) {
        LOGE("vkCreateDevice failed: %d", static_cast<int>(r));
        return VK_NULL_HANDLE;
    }
    return dev;
}

bool vk_bridge_load_instance_procs(VkInstance inst) {
    auto gp = g_vk.vkGetInstanceProcAddr;
    g_vk.vkDestroyInstance = reinterpret_cast<PFN_vkDestroyInstance>(gp(inst, "vkDestroyInstance"));
    g_vk.vkEnumPhysDevs = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(gp(inst, "vkEnumeratePhysicalDevices"));
    g_vk.vkGetPhysProps = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(gp(inst, "vkGetPhysicalDeviceProperties"));
    g_vk.vkGetQueueFamProps = reinterpret_cast<PFN_vkGetPhysicalDeviceQueueFamilyProperties>(gp(inst, "vkGetPhysicalDeviceQueueFamilyProperties"));
    g_vk.vkGetMemProps = reinterpret_cast<PFN_vkGetPhysicalDeviceMemoryProperties>(gp(inst, "vkGetPhysicalDeviceMemoryProperties"));
    g_vk.vkEnumDevExt = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(gp(inst, "vkEnumerateDeviceExtensionProperties"));
    g_vk.vkCreateDevice = reinterpret_cast<PFN_vkCreateDevice>(gp(inst, "vkCreateDevice"));
    g_vk.vkDestroyDevice = reinterpret_cast<PFN_vkDestroyDevice>(gp(inst, "vkDestroyDevice"));
    g_vk.vkGetDeviceProcAddr = reinterpret_cast<PFN_vkGetDeviceProcAddr>(gp(inst, "vkGetDeviceProcAddr"));
    g_vk.vkGetDeviceQueue = reinterpret_cast<PFN_vkGetDeviceQueue>(gp(inst, "vkGetDeviceQueue"));
    return g_vk.vkEnumPhysDevs && g_vk.vkCreateDevice && g_vk.vkGetDeviceProcAddr;
}

bool vk_bridge_load_device_procs(VkDevice dev) {
    auto dp = g_vk.vkGetDeviceProcAddr;
    g_vk.vkCreateCommandPool = reinterpret_cast<PFN_vkCreateCommandPool>(dp(dev, "vkCreateCommandPool"));
    g_vk.vkDestroyCommandPool = reinterpret_cast<PFN_vkDestroyCommandPool>(dp(dev, "vkDestroyCommandPool"));
    g_vk.vkAllocateCommandBuffers = reinterpret_cast<PFN_vkAllocateCommandBuffers>(dp(dev, "vkAllocateCommandBuffers"));
    g_vk.vkBeginCommandBuffer = reinterpret_cast<PFN_vkBeginCommandBuffer>(dp(dev, "vkBeginCommandBuffer"));
    g_vk.vkEndCommandBuffer = reinterpret_cast<PFN_vkEndCommandBuffer>(dp(dev, "vkEndCommandBuffer"));
    g_vk.vkResetCommandBuffer = reinterpret_cast<PFN_vkResetCommandBuffer>(dp(dev, "vkResetCommandBuffer"));
    g_vk.vkCreateFence = reinterpret_cast<PFN_vkCreateFence>(dp(dev, "vkCreateFence"));
    g_vk.vkDestroyFence = reinterpret_cast<PFN_vkDestroyFence>(dp(dev, "vkDestroyFence"));
    g_vk.vkWaitForFences = reinterpret_cast<PFN_vkWaitForFences>(dp(dev, "vkWaitForFences"));
    g_vk.vkResetFences = reinterpret_cast<PFN_vkResetFences>(dp(dev, "vkResetFences"));
    g_vk.vkQueueSubmit = reinterpret_cast<PFN_vkQueueSubmit>(dp(dev, "vkQueueSubmit"));
    g_vk.vkDeviceWaitIdle = reinterpret_cast<PFN_vkDeviceWaitIdle>(dp(dev, "vkDeviceWaitIdle"));
    g_vk.vkCreateImage = reinterpret_cast<PFN_vkCreateImage>(dp(dev, "vkCreateImage"));
    g_vk.vkDestroyImage = reinterpret_cast<PFN_vkDestroyImage>(dp(dev, "vkDestroyImage"));
    g_vk.coreVkCreateImage = g_vk.vkCreateImage;
    g_vk.coreVkDestroyImage = g_vk.vkDestroyImage;
    g_vk.vkGetImageMemoryRequirements = reinterpret_cast<PFN_vkGetImageMemoryRequirements>(dp(dev, "vkGetImageMemoryRequirements"));
    g_vk.vkAllocateMemory = reinterpret_cast<PFN_vkAllocateMemory>(dp(dev, "vkAllocateMemory"));
    g_vk.vkFreeMemory = reinterpret_cast<PFN_vkFreeMemory>(dp(dev, "vkFreeMemory"));
    g_vk.vkBindImageMemory = reinterpret_cast<PFN_vkBindImageMemory>(dp(dev, "vkBindImageMemory"));
    g_vk.vkCmdPipelineBarrier = reinterpret_cast<PFN_vkCmdPipelineBarrier>(dp(dev, "vkCmdPipelineBarrier"));
    g_vk.vkCmdCopyImage = reinterpret_cast<PFN_vkCmdCopyImage>(dp(dev, "vkCmdCopyImage"));
    g_vk.vkCreateBuffer = reinterpret_cast<PFN_vkCreateBuffer>(dp(dev, "vkCreateBuffer"));
    g_vk.vkDestroyBuffer = reinterpret_cast<PFN_vkDestroyBuffer>(dp(dev, "vkDestroyBuffer"));
    g_vk.vkGetBufferMemoryRequirements = reinterpret_cast<PFN_vkGetBufferMemoryRequirements>(dp(dev, "vkGetBufferMemoryRequirements"));
    g_vk.vkBindBufferMemory = reinterpret_cast<PFN_vkBindBufferMemory>(dp(dev, "vkBindBufferMemory"));
    g_vk.vkMapMemory = reinterpret_cast<PFN_vkMapMemory>(dp(dev, "vkMapMemory"));
    g_vk.vkUnmapMemory = reinterpret_cast<PFN_vkUnmapMemory>(dp(dev, "vkUnmapMemory"));
    g_vk.vkCmdCopyImageToBuffer = reinterpret_cast<PFN_vkCmdCopyImageToBuffer>(dp(dev, "vkCmdCopyImageToBuffer"));
    g_vk.vkGetAhbProps = reinterpret_cast<PFN_vkGetAndroidHardwareBufferPropertiesANDROID>(
        dp(dev, "vkGetAndroidHardwareBufferPropertiesANDROID")
    );
    return g_vk.vkCreateCommandPool && g_vk.vkAllocateCommandBuffers && g_vk.vkBeginCommandBuffer &&
           g_vk.vkEndCommandBuffer && g_vk.vkQueueSubmit && g_vk.vkWaitForFences &&
           g_vk.vkCreateFence && g_vk.vkCmdPipelineBarrier && g_vk.vkCmdCopyImageToBuffer;
}

void vk_bridge_destroy_vulkan_device_instance() {
    vk_bridge_teardown_gl_and_xfer();
    if (g_vk.hasNeg && g_vk.neg.destroy_device) {
        try { g_vk.neg.destroy_device(); } catch (...) {}
    }
    if (g_vk.device != VK_NULL_HANDLE && g_vk.vkDestroyDevice) {
        g_vk.vkDestroyDevice(g_vk.device, nullptr);
        g_vk.device = VK_NULL_HANDLE;
    }
    if (g_vk.instance != VK_NULL_HANDLE && g_vk.vkDestroyInstance) {
        g_vk.vkDestroyInstance(g_vk.instance, nullptr);
        g_vk.instance = VK_NULL_HANDLE;
    }
    {
        std::lock_guard<std::mutex> lk(g_vk.imageMetaMutex);
        g_vk.imageMetas.clear();
    }
    g_vk.coreVkCreateImage = nullptr;
    g_vk.coreVkDestroyImage = nullptr;
    g_vk.gpu = VK_NULL_HANDLE;
    g_vk.queue = VK_NULL_HANDLE;
    g_vk.initialized = false;
    g_vk.hasSubmittedImage = false;
    g_vk.blankFrame = false;
    g_vk.srcImage = VK_NULL_HANDLE;
    g_vk.waitSemaphores.clear();
    g_vk.pendingCmds.clear();
    g_vk.signalSemaphore = VK_NULL_HANDLE;
}

void vk_bridge_context_reset() {
    if (!g_vk.active || !ensure_vulkan_loader()) {
        set_last_error("Vulkan driver failed to load on this device");
        return;
    }
    init_ahb_egl_symbols();
    if (g_vk.initialized) {
        vk_bridge_destroy_vulkan_device_instance();
    }

    VkApplicationInfo defaultApp{};
    defaultApp.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    defaultApp.pApplicationName = "IGRUXA";
    defaultApp.applicationVersion = VK_MAKE_VERSION(1, 0, 0);
    defaultApp.pEngineName = "PCSX2";
    defaultApp.engineVersion = VK_MAKE_VERSION(1, 0, 0);
    defaultApp.apiVersion = VK_API_VERSION_1_1;

    const VkApplicationInfo* appInfo =
        (g_vk.hasNeg && g_vk.neg.get_application_info) ? g_vk.neg.get_application_info() : nullptr;
    if (!appInfo) appInfo = &defaultApp;

    if (g_vk.hasNeg && g_vk.neg.interface_version >= 2 && g_vk.neg.create_instance) {
        g_vk.instance = g_vk.neg.create_instance(
            g_vk.vkGetInstanceProcAddr, appInfo, &vk_bridge_create_instance_wrapper, nullptr
        );
    } else {
        VkInstanceCreateInfo ici{};
        ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
        ici.pApplicationInfo = appInfo;
        if (g_vk.vkCreateInstance(&ici, nullptr, &g_vk.instance) != VK_SUCCESS) {
            g_vk.instance = VK_NULL_HANDLE;
        }
    }
    if (g_vk.instance == VK_NULL_HANDLE || !vk_bridge_load_instance_procs(g_vk.instance)) {
        set_last_error("Failed to create Vulkan instance");
        vk_bridge_destroy_vulkan_device_instance();
        return;
    }

    uint32_t gpuCount = 0;
    g_vk.vkEnumPhysDevs(g_vk.instance, &gpuCount, nullptr);
    if (gpuCount == 0) {
        set_last_error("No Vulkan GPU found on device");
        vk_bridge_destroy_vulkan_device_instance();
        return;
    }
    std::vector<VkPhysicalDevice> gpus(gpuCount);
    g_vk.vkEnumPhysDevs(g_vk.instance, &gpuCount, gpus.data());

    retro_vulkan_context vkCtx{};
    bool created = false;
    if (g_vk.hasNeg && g_vk.neg.interface_version >= 2 && g_vk.neg.create_device2) {
        created = g_vk.neg.create_device2(
            &vkCtx, g_vk.instance, gpus[0], VK_NULL_HANDLE,
            g_vk.vkGetInstanceProcAddr, &vk_bridge_create_device_wrapper, nullptr
        );
        if (!created) {
            created = g_vk.neg.create_device2(
                &vkCtx, g_vk.instance, VK_NULL_HANDLE, VK_NULL_HANDLE,
                g_vk.vkGetInstanceProcAddr, &vk_bridge_create_device_wrapper, nullptr
            );
        }
    } else if (g_vk.hasNeg && g_vk.neg.create_device) {
        created = g_vk.neg.create_device(
            &vkCtx, g_vk.instance, gpus[0], VK_NULL_HANDLE,
            g_vk.vkGetInstanceProcAddr, nullptr, 0, nullptr, 0, nullptr
        );
    }
    if (!created || vkCtx.device == VK_NULL_HANDLE || vkCtx.queue == VK_NULL_HANDLE) {
        set_last_error("Failed to initialize Vulkan logical device for PS2");
        vk_bridge_destroy_vulkan_device_instance();
        return;
    }

    g_vk.gpu = vkCtx.gpu;
    g_vk.device = vkCtx.device;
    g_vk.queue = vkCtx.queue;
    g_vk.queueFamilyIndex = vkCtx.queue_family_index;

    VkPhysicalDeviceProperties props{};
    if (g_vk.vkGetPhysProps) {
        g_vk.vkGetPhysProps(g_vk.gpu, &props);
        g_vk.gpuName = props.deviceName;
    } else {
        g_vk.gpuName = "Vulkan GPU";
    }
    if (g_vk.vkGetMemProps) {
        g_vk.vkGetMemProps(g_vk.gpu, &g_vk.memProps);
    }

    if (!vk_bridge_load_device_procs(g_vk.device)) {
        set_last_error("Missing required Vulkan device functions");
        vk_bridge_destroy_vulkan_device_instance();
        return;
    }

    VkCommandPoolCreateInfo cpci{};
    cpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    cpci.queueFamilyIndex = g_vk.queueFamilyIndex;
    if (g_vk.vkCreateCommandPool(g_vk.device, &cpci, nullptr, &g_vk.cmdPool) != VK_SUCCESS) {
        vk_bridge_destroy_vulkan_device_instance();
        return;
    }
    VkCommandBufferAllocateInfo cbai{};
    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbai.commandPool = g_vk.cmdPool;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (g_vk.vkAllocateCommandBuffers(g_vk.device, &cbai, &g_vk.cmdBuf) != VK_SUCCESS) {
        vk_bridge_destroy_vulkan_device_instance();
        return;
    }
    VkFenceCreateInfo fci{};
    fci.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    fci.flags = VK_FENCE_CREATE_SIGNALED_BIT;
    if (g_vk.vkCreateFence(g_vk.device, &fci, nullptr, &g_vk.fence) != VK_SUCCESS) {
        vk_bridge_destroy_vulkan_device_instance();
        return;
    }

    g_vk.iface = {};
    g_vk.iface.interface_type = RETRO_HW_RENDER_INTERFACE_VULKAN_TYPE;
    g_vk.iface.interface_version = RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION;
    g_vk.iface.handle = &g_vk;
    g_vk.iface.instance = g_vk.instance;
    g_vk.iface.gpu = g_vk.gpu;
    g_vk.iface.device = g_vk.device;
    g_vk.iface.get_device_proc_addr = &hooked_vkGetDeviceProcAddr;
    g_vk.iface.get_instance_proc_addr = g_vk.vkGetInstanceProcAddr;
    g_vk.iface.queue = g_vk.queue;
    g_vk.iface.queue_index = g_vk.queueFamilyIndex;
    g_vk.iface.set_image = &vk_iface_set_image;
    g_vk.iface.get_sync_index = &vk_iface_get_sync_index;
    g_vk.iface.get_sync_index_mask = &vk_iface_get_sync_index_mask;
    g_vk.iface.set_command_buffers = &vk_iface_set_command_buffers;
    g_vk.iface.wait_sync_index = &vk_iface_wait_sync_index;
    g_vk.iface.lock_queue = &vk_iface_lock_queue;
    g_vk.iface.unlock_queue = &vk_iface_unlock_queue;
    g_vk.iface.set_signal_semaphore = &vk_iface_set_signal_semaphore;

    vk_bridge_init_gl();
    g_vk.initialized = true;
    g_perf.vkActive.store(true, std::memory_order_relaxed);
    set_renderer_label(g_vk.ahbExtEnabled ? ("VK (" + g_vk.gpuName + ")") : ("VK-BUF (" + g_vk.gpuName + ")"));
    LOGI("Vulkan->GLES3 bridge initialized on %s (ahbExt=%d)", g_vk.gpuName.c_str(), g_vk.ahbExtEnabled ? 1 : 0);

    if (g_vk.coreHwCb.context_reset) {
        try {
            g_vk.coreHwCb.context_reset();
        } catch (const std::exception& e) {
            LOGE("Exception in Vulkan core context_reset: %s", e.what());
            set_last_error(e.what());
        } catch (...) {
            LOGE("Unknown exception in Vulkan core context_reset");
            set_last_error("Vulkan context_reset failed");
        }
    }
}

void vk_bridge_context_destroy() {
    if (g_vk.coreHwCb.context_destroy) {
        try {
            g_vk.coreHwCb.context_destroy();
        } catch (...) {
            LOGE("Exception in Vulkan core context_destroy");
        }
    }
    vk_bridge_destroy_vulkan_device_instance();
}

} // namespace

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
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeGetPerfStats(
    JNIEnv* env, jclass /*clazz*/
) {
    jlong values[9];
    values[0] = static_cast<jlong>(g_perf.fpsX10.load(std::memory_order_relaxed));
    values[1] = static_cast<jlong>(g_perf.emuAvgUs.load(std::memory_order_relaxed));
    values[2] = static_cast<jlong>(g_perf.emuMaxUs.load(std::memory_order_relaxed));
    values[3] = static_cast<jlong>(g_perf.glAvgUs.load(std::memory_order_relaxed));
    values[4] = static_cast<jlong>(g_perf.cpuAvgUs.load(std::memory_order_relaxed));
    values[5] = static_cast<jlong>(g_perf.preCbAvgUs.load(std::memory_order_relaxed));
    values[6] = static_cast<jlong>(g_perf.runHzX10.load(std::memory_order_relaxed));
    jlong flags = 0;
    if (g_perf.hwActive.load(std::memory_order_relaxed)) flags |= 1;
    if (g_perf.vkActive.load(std::memory_order_relaxed)) flags |= 2;
    if (g_perf.ahbZeroCopy.load(std::memory_order_relaxed)) flags |= 4;
    if (g_perf.glesSharedGuard.load(std::memory_order_relaxed)) flags |= 8;
    values[7] = flags;
    values[8] = static_cast<jlong>(g_cpuAff.active.load(std::memory_order_relaxed) ? 1 : 0);
    jlongArray out = env->NewLongArray(9);
    if (out) env->SetLongArrayRegion(out, 0, 9, values);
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
    const double glMs = static_cast<double>(g_perf.glAvgUs.load(std::memory_order_relaxed)) / 1000.0;
    const int vk = g_perf.vkActive.load(std::memory_order_relaxed) ? 1 : 0;
    const int ahb = g_perf.ahbZeroCopy.load(std::memory_order_relaxed) ? 1 : 0;
    const int guard = g_perf.glesSharedGuard.load(std::memory_order_relaxed) ? 1 : 0;
    const int pinned = g_cpuAff.active.load(std::memory_order_relaxed) ? 1 : 0;
    const std::string th = sample_threads_and_clocks();
    char line[768];
    std::snprintf(
        line, sizeof(line),
        "fps=%.1f run=%.1f emu=%.1f(max=%.1f) cpu=%.1f gl=%.1f vk=%d ahb=%d guard=%d pin=%d%s%s",
        fps, runHz, wallMs, maxMs, cpuMs, glMs, vk, ahb, guard, pinned,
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

extern "C" JNIEXPORT jstring JNICALL
Java_com_garickbox_igruxa_core_UpscaleNativeBridge_nativeProbeHardwareProfile(
    JNIEnv* env, jclass /*clazz*/
) {
    long ncpu = sysconf(_SC_NPROCESSORS_CONF);
    if (ncpu < 1) ncpu = 1;
    if (ncpu > 32) ncpu = 32;
    long freqs[32]{};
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
    int bigCores = 0;
    if (maxKhz > 0) {
        const long bigThresh = (maxKhz * 85L) / 100L;
        for (long c = 0; c < ncpu; ++c) {
            if (freqs[c] >= bigThresh) bigCores++;
        }
    }
    if (bigCores <= 0) bigCores = static_cast<int>(ncpu);

    int vkOk = 0;
    int vkMajor = 0;
    int vkMinor = 0;
    unsigned vkVendor = 0;
    std::string gpuName;

    if (ensure_vulkan_loader()) {
        VkApplicationInfo app{};
        app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
        app.pApplicationName = "IGRUXA_PROBE";
        app.applicationVersion = VK_MAKE_VERSION(1, 0, 0);
        app.apiVersion = VK_API_VERSION_1_1;

        VkInstanceCreateInfo ici{};
        ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
        ici.pApplicationInfo = &app;

        VkInstance inst = VK_NULL_HANDLE;
        if (g_vk.vkCreateInstance(&ici, nullptr, &inst) != VK_SUCCESS || inst == VK_NULL_HANDLE) {
            app.apiVersion = VK_API_VERSION_1_0;
            if (g_vk.vkCreateInstance(&ici, nullptr, &inst) != VK_SUCCESS) {
                inst = VK_NULL_HANDLE;
            }
        }
        if (inst != VK_NULL_HANDLE) {
            auto pDestroyInst = reinterpret_cast<PFN_vkDestroyInstance>(
                g_vk.vkGetInstanceProcAddr(inst, "vkDestroyInstance")
            );
            auto pEnumDevs = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(
                g_vk.vkGetInstanceProcAddr(inst, "vkEnumeratePhysicalDevices")
            );
            auto pGetProps = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(
                g_vk.vkGetInstanceProcAddr(inst, "vkGetPhysicalDeviceProperties")
            );
            if (pEnumDevs && pGetProps) {
                uint32_t count = 0;
                if (pEnumDevs(inst, &count, nullptr) == VK_SUCCESS && count > 0) {
                    std::vector<VkPhysicalDevice> gpus(count);
                    if (pEnumDevs(inst, &count, gpus.data()) == VK_SUCCESS && count > 0) {
                        VkPhysicalDeviceProperties props{};
                        pGetProps(gpus[0], &props);
                        vkOk = 1;
                        vkMajor = static_cast<int>(VK_VERSION_MAJOR(props.apiVersion));
                        vkMinor = static_cast<int>(VK_VERSION_MINOR(props.apiVersion));
                        vkVendor = props.vendorID;
                        gpuName = props.deviceName;
                        for (char& ch : gpuName) {
                            if (ch == '|') ch = ' ';
                        }
                    }
                }
            }
            if (pDestroyInst) pDestroyInst(inst, nullptr);
        }
    }

    char out[512];
    std::snprintf(
        out, sizeof(out),
        "%ld|%d|%ld|%d|%d.%d|%u|%s",
        ncpu, bigCores, maxKhz / 1000L, vkOk, vkMajor, vkMinor, vkVendor, gpuName.c_str()
    );
    return env->NewStringUTF(out);
}
#else
namespace {
void set_last_error(const char*) {}
void clear_last_error() {}
void reset_perf_monitor() {}
void cpu_affinity_tick(uint64_t) {}
void perf_on_video_presented(bool) {}
int64_t thread_cpu_now_ns() { return 0; }
void perf_record_run_sample(int64_t, int64_t, int64_t, int64_t) {}
void proxy_retro_log(enum retro_log_level, const char*, ...) {}
} // namespace
#endif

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
            Px E = r0[x], B = rM1[x], D = r0[xm1], F = r0[xp1], H = rP1[x];
            int ox = x * 2;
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
                Px E = r0[x], B = rM1[x], D = r0[x - 1], F = r0[x + 1], H = rP1[x];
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
            Px E = r0[x], B = rM1[x], D = r0[xm1], F = r0[xp1], H = rP1[x];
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
            Px e0 = E, e1 = E, e2 = E, e3 = E, e4 = E, e5 = E, e6 = E, e7 = E, e8 = E;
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
                Px E = r0[x], B = rM1[x], D = r0[x - 1], F = r0[x + 1], H = rP1[x];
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
                Px e0 = E, e1 = E, e2 = E, e3 = E, e4 = E, e5 = E, e6 = E, e7 = E, e8 = E;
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

        execute_strip(job, 0, job.h / slices);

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
    int upscaleScale = 2; // 1 = off, 2 = 2xBR, 3 = 3xBR
    bool passthrough = false;
    bool isPcsx2 = false;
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
#ifdef __ANDROID__
    if (g_glGuard.enabled) {
        GlesGuardContext::capture(g_glGuard.hostState);
    }
#endif
    try {
        g_state.realHwContextReset();
    } catch (const std::exception& e) {
        LOGE("Uncaught C++ exception in context_reset: %s", e.what());
        set_last_error(e.what());
        g_state.coreFailed = true;
        if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
    } catch (...) {
        LOGE("Uncaught unknown C++ exception in context_reset");
        set_last_error("Uncaught unknown C++ exception in context_reset");
        g_state.coreFailed = true;
        if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
    }
#ifdef __ANDROID__
    if (g_glGuard.enabled) {
        GlesGuardContext::capture(g_glGuard.coreState);
        GlesGuardContext::restore(g_glGuard.hostState);
    }
#endif
}

void guarded_hw_context_destroy() {
    if (!g_state.realHwContextDestroy) return;
#ifdef __ANDROID__
    if (g_glGuard.enabled && g_glGuard.coreState.valid) {
        GlesGuardContext::capture(g_glGuard.hostState);
        GlesGuardContext::restore(g_glGuard.coreState);
    }
#endif
    try {
        g_state.realHwContextDestroy();
    } catch (...) {
        LOGE("Caught C++ exception in context_destroy");
    }
#ifdef __ANDROID__
    if (g_glGuard.enabled) {
        g_glGuard.coreState.valid = false;
        GlesGuardContext::restore(g_glGuard.hostState);
    }
#endif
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

int16_t proxy_input_state(unsigned port, unsigned device, unsigned index, unsigned id) {
    const retro_input_state_t hostInput = g_state.pendingInputState;
    if (!hostInput) return 0;
    if (device == RETRO_DEVICE_JOYPAD && id == RETRO_DEVICE_ID_JOYPAD_MASK) {
        uint16_t mask = 0;
        for (unsigned b = 0; b < 16u; ++b) {
            if (hostInput(port, RETRO_DEVICE_JOYPAD, index, b) != 0) {
                mask |= static_cast<uint16_t>(1u << b);
            }
        }
        return static_cast<int16_t>(mask);
    }
    return hostInput(port, device, index, id);
}

bool proxy_environment(unsigned cmd, void* data) {
    if (cmd == RETRO_ENVIRONMENT_GET_INPUT_BITMASKS) {
        if (g_state.hostEnv) g_state.hostEnv(cmd, data);
        return true;
    }

#ifdef __ANDROID__
    if (cmd == RETRO_ENVIRONMENT_GET_LOG_INTERFACE && data != nullptr) {
        auto* logCb = static_cast<struct retro_log_callback*>(data);
        if (g_state.hostEnv && g_state.hostEnv(cmd, logCb)) {
            g_hostLogCb = logCb->log;
        } else {
            g_hostLogCb = nullptr;
        }
        logCb->log = &proxy_retro_log;
        return true;
    }

    if (cmd == RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER && data != nullptr) {
        if (g_state.isPcsx2) {
            unsigned pref = RETRO_HW_CONTEXT_OPENGLES_VERSION;
            if (g_state.hostEnv) {
                struct retro_variable rv { "pcsx2_renderer", nullptr };
                if (g_state.hostEnv(RETRO_ENVIRONMENT_GET_VARIABLE, &rv) && rv.value != nullptr) {
                    if (std::strcmp(rv.value, "OpenGL") == 0) {
                        pref = RETRO_HW_CONTEXT_OPENGLES_VERSION;
                    } else if (std::strcmp(rv.value, "Software (HW)") == 0 ||
                               std::strcmp(rv.value, "Software (SW)") == 0) {
                        pref = RETRO_HW_CONTEXT_NONE;
                    } else if (ensure_vulkan_loader()) {
                        pref = RETRO_HW_CONTEXT_VULKAN;
                    }
                } else if (ensure_vulkan_loader()) {
                    pref = RETRO_HW_CONTEXT_VULKAN;
                }
            } else if (ensure_vulkan_loader()) {
                pref = RETRO_HW_CONTEXT_VULKAN;
            }
            *static_cast<unsigned*>(data) = pref;
            return true;
        }
        return g_state.hostEnv ? g_state.hostEnv(cmd, data) : false;
    }

    if (cmd == RETRO_ENVIRONMENT_GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT && data != nullptr) {
        auto* probe = static_cast<struct retro_hw_render_context_negotiation_interface*>(data);
        if (probe->interface_type == RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN_TYPE) {
            probe->interface_version = RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN_VERSION;
            return true;
        }
        return false;
    }

    if (cmd == RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE && data != nullptr) {
        const auto* base = static_cast<const struct retro_hw_render_context_negotiation_interface*>(data);
        if (base->interface_type == RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN_TYPE) {
            const auto* vkNeg = static_cast<const struct retro_hw_render_context_negotiation_interface_vulkan*>(data);
            g_vk.neg = {};
            g_vk.neg.interface_type = vkNeg->interface_type;
            g_vk.neg.interface_version = vkNeg->interface_version;
            g_vk.neg.get_application_info = vkNeg->get_application_info;
            g_vk.neg.create_device = vkNeg->create_device;
            g_vk.neg.destroy_device = vkNeg->destroy_device;
            if (vkNeg->interface_version >= 2) {
                g_vk.neg.create_instance = vkNeg->create_instance;
                g_vk.neg.create_device2 = vkNeg->create_device2;
            }
            g_vk.hasNeg = true;
            return true;
        }
        return false;
    }

    if (cmd == RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE && data != nullptr) {
        if (g_vk.active && g_vk.initialized) {
            *static_cast<const struct retro_hw_render_interface_vulkan**>(data) = &g_vk.iface;
            return true;
        }
        return false;
    }

    if (cmd == RETRO_ENVIRONMENT_SET_HW_SHARED_CONTEXT) {
        if (g_state.isPcsx2 && !g_vk.active) {
            g_glGuard.enabled = true;
            g_perf.glesSharedGuard.store(true, std::memory_order_relaxed);
            return true;
        }
        return g_state.hostEnv ? g_state.hostEnv(cmd, data) : false;
    }
#endif

    if (cmd == RETRO_ENVIRONMENT_SET_HW_RENDER && data != nullptr) {
        auto* cb = static_cast<struct retro_hw_render_callback*>(data);
#ifdef __ANDROID__
        // Desktop GL / Direct3D do not exist on Android EGL; reject cleanly so PCSX2
        // tries OpenGL ES 3.1 next instead of LibretroDroid blindly accepting desktop GL.
        if (cb->context_type != RETRO_HW_CONTEXT_VULKAN &&
            cb->context_type != RETRO_HW_CONTEXT_OPENGLES2 &&
            cb->context_type != RETRO_HW_CONTEXT_OPENGLES3 &&
            cb->context_type != RETRO_HW_CONTEXT_OPENGLES_VERSION &&
            cb->context_type != RETRO_HW_CONTEXT_NONE) {
            return false;
        }

        if (cb->context_type == RETRO_HW_CONTEXT_VULKAN) {
            if (!ensure_vulkan_loader()) {
                return false;
            }
            g_state.passthrough = true;
            g_state.upscaleScale = 1;
            g_vk.active = true;
            g_vk.initialized = false;
            g_vk.hasNeg = false;
            g_vk.coreHwCb = *cb;

            struct retro_hw_render_callback shadow{};
            shadow.context_type = RETRO_HW_CONTEXT_OPENGLES3;
            shadow.version_major = 3;
            shadow.version_minor = 0;
            shadow.depth = false;
            shadow.stencil = false;
            shadow.bottom_left_origin = false;
            shadow.cache_context = false;
            shadow.context_reset = &vk_bridge_context_reset;
            shadow.context_destroy = &vk_bridge_context_destroy;

            bool ok = g_state.hostEnv ? g_state.hostEnv(cmd, &shadow) : false;
            g_vk.hostGetCurrentFramebuffer = shadow.get_current_framebuffer;
            cb->get_current_framebuffer = nullptr;
            cb->get_proc_address = nullptr;
            if (!ok) {
                g_vk.active = false;
            }
            return ok;
        }
        g_vk.active = false;
#endif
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
            if (g_perf.firstCbUs < 0 && g_perf.runStartNs > 0) {
                const int64_t nowNs = std::chrono::duration_cast<std::chrono::nanoseconds>(
                    std::chrono::steady_clock::now().time_since_epoch()
                ).count();
                g_perf.firstCbUs = (nowNs - g_perf.runStartNs) / 1000LL;
            }
            const auto tGl0 = std::chrono::steady_clock::now();

            if (g_vk.active) {
                const VkPreparedFrame prep = vk_bridge_prepare_frame(width, height);
                g_state.hostVideo(data, width, height, pitch);
                if (prep.ready) {
                    if (prep.isBlank) {
                        vk_bridge_draw_blank(width, height);
                    } else {
                        vk_bridge_draw_quad(prep.texId, prep.useOes, prep.swapRB, prep.copyW, prep.copyH);
                    }
                }
            } else {
                if (!g_perf.rendererCaptured.load(std::memory_order_acquire)) {
                    const GLubyte* r = glGetString(GL_RENDERER);
                    if (r) {
                        set_renderer_label(std::string("GL (") + reinterpret_cast<const char*>(r) + ")");
                    }
                }
                GlesStateSnapshot midState{};
                if (g_glGuard.enabled) {
                    GlesGuardContext::capture(midState);
                }
                GlesGuardContext::setCleanHostDefaults();
                g_state.hostVideo(data, width, height, pitch);
                if (g_glGuard.enabled) {
                    GlesGuardContext::restore(midState);
                } else {
                    safe_glBindProgramPipeline(0);
                    glBindVertexArray(0);
                    glUseProgram(0);
                    glActiveTexture(GL_TEXTURE0);
                }
            }

            const auto tGl1 = std::chrono::steady_clock::now();
            g_perf.glTickAccumUs += std::chrono::duration_cast<std::chrono::microseconds>(tGl1 - tGl0).count();
            perf_on_video_presented(true);
            return;
        }
#endif
        const auto tGl0 = std::chrono::steady_clock::now();
        g_state.hostVideo(data, width, height, pitch);
        const auto tGl1 = std::chrono::steady_clock::now();
#ifdef __ANDROID__
        g_perf.glTickAccumUs += std::chrono::duration_cast<std::chrono::microseconds>(tGl1 - tGl0).count();
#else
        (void)tGl0;
        (void)tGl1;
#endif
        if (data != nullptr && width > 0 && height > 0) {
#ifdef __ANDROID__
            if (g_state.isPcsx2 && !g_perf.rendererCaptured.load(std::memory_order_acquire)) {
                set_renderer_label("Software (CPU)");
            }
#endif
            perf_on_video_presented(false);
        }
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
    if (corePath.find("libpcsx2") != std::string::npos || corePath.find("pcsx2") != std::string::npos) {
        g_state.isPcsx2 = true;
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
    if (g_state.set_input_state && g_state.pendingInputState) g_state.set_input_state(&proxy_input_state);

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
    if (g_state.set_input_state) g_state.set_input_state(cb ? &proxy_input_state : nullptr);
}

unsigned retro_api_version(void) {
    return g_state.api_version ? g_state.api_version() : RETRO_API_VERSION;
}

void retro_init(void) {
    clear_last_error();
    reset_perf_monitor();
#ifdef __ANDROID__
    g_glGuard = GlesGuardContext{};
    g_vk.active = false;
    g_vk.ahbFailed = false;
#endif
    ensure_core_loaded();
    if (!g_state.init || g_state.coreFailed) return;
    try {
        g_state.init();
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
    if (g_state.deinit) {
        try { g_state.deinit(); } catch (...) {}
    }
#ifdef __ANDROID__
    if (g_vk.initialized) {
        vk_bridge_destroy_vulkan_device_instance();
    }
    g_vk.active = false;
    g_vk.hasNeg = false;
    g_glGuard = GlesGuardContext{};
#endif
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
        info->library_version = "2.1";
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
    if (g_state.reset && !g_state.coreFailed) {
        try { g_state.reset(); } catch (...) { g_state.coreFailed = true; }
    }
}

void retro_run(void) {
    if (g_state.coreFailed) return;
    if (!g_state.passthrough && (g_state.frameTick < 4 || (g_state.frameTick & 15u) == 0u)) {
        refresh_upscale_mode();
    }
    g_state.frameTick++;
    if (g_state.run) {
#ifdef __ANDROID__
        g_perf.glTickAccumUs = 0;
        g_perf.firstCbUs = -1;
        const auto tRun0 = std::chrono::steady_clock::now();
        g_perf.runStartNs = std::chrono::duration_cast<std::chrono::nanoseconds>(tRun0.time_since_epoch()).count();
        cpu_affinity_tick(g_state.frameTick);
        const int64_t tCpu0 = thread_cpu_now_ns();

        if (g_glGuard.enabled) {
            GlesGuardContext::capture(g_glGuard.hostState);
            if (g_glGuard.coreState.valid) {
                GlesGuardContext::restore(g_glGuard.coreState);
            }
        }
#endif
        try {
            g_state.run();
        } catch (const std::exception& e) {
#ifdef __ANDROID__
            if (g_glGuard.enabled) {
                GlesGuardContext::restore(g_glGuard.hostState);
            }
#endif
            LOGE("Uncaught exception in retro_run: %s", e.what());
            set_last_error(e.what());
            g_state.coreFailed = true;
            if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
            return;
        } catch (...) {
#ifdef __ANDROID__
            if (g_glGuard.enabled) {
                GlesGuardContext::restore(g_glGuard.hostState);
            }
#endif
            LOGE("Uncaught unknown exception in retro_run");
            set_last_error("Uncaught unknown exception in retro_run");
            g_state.coreFailed = true;
            if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
            return;
        }

#ifdef __ANDROID__
        if (g_glGuard.enabled) {
            GlesGuardContext::capture(g_glGuard.coreState);
            GlesGuardContext::restore(g_glGuard.hostState);
        }
        const int64_t tCpu1 = thread_cpu_now_ns();
        const auto tRun1 = std::chrono::steady_clock::now();
        const int64_t totalRunUs = std::chrono::duration_cast<std::chrono::microseconds>(tRun1 - tRun0).count();
        const int64_t cpuRunUs = (tCpu1 > tCpu0) ? ((tCpu1 - tCpu0) / 1000LL) : 0;
        perf_record_run_sample(totalRunUs, g_perf.glTickAccumUs, cpuRunUs, g_perf.firstCbUs);
#endif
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
