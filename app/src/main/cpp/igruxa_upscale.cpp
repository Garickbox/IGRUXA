#include <algorithm>
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef __ANDROID__
#include <android/log.h>
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "IGRUXA_UPSCALE", __VA_ARGS__)
#else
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
    RETRO_ENVIRONMENT_SET_PIXEL_FORMAT   = 10,
    RETRO_ENVIRONMENT_GET_VARIABLE       = 15,
    RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO = 32,
    RETRO_ENVIRONMENT_SET_GEOMETRY       = 37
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
// YUV Lookup Table (256 KB once) & Fast Pixel Blending
// ============================================================================
uint32_t g_yuv565[65536];
std::once_flag g_lut_once;

void ensure_yuv_lut() {
    std::call_once(g_lut_once, []() {
        for (uint32_t c = 0; c < 65536; ++c) {
            uint32_t r = ((c >> 11) & 0x1F) * 255 / 31;
            uint32_t g = ((c >> 5) & 0x3F) * 255 / 63;
            uint32_t b = (c & 0x1F) * 255 / 31;
            int y = static_cast<int>(0.299 * r + 0.587 * g + 0.114 * b + 0.5);
            int u = static_cast<int>(-0.168736 * r - 0.331264 * g + 0.5 * b + 128.5);
            int v = static_cast<int>(0.5 * r - 0.418688 * g - 0.081312 * b + 128.5);
            y = std::clamp(y, 0, 255);
            u = std::clamp(u, 0, 255);
            v = std::clamp(v, 0, 255);
            g_yuv565[c] = (static_cast<uint32_t>(y) << 16)
                        | (static_cast<uint32_t>(u) << 8)
                        | static_cast<uint32_t>(v);
        }
    });
}

// --- RGB565 helpers ---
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
    uint32_t pa = g_yuv565[a];
    uint32_t pb = g_yuv565[b];
    int dy = static_cast<int>(pa >> 16) - static_cast<int>(pb >> 16);
    int du = static_cast<int>((pa >> 8) & 0xFF) - static_cast<int>((pb >> 8) & 0xFF);
    int dv = static_cast<int>(pa & 0xFF) - static_cast<int>(pb & 0xFF);
    if (dy < 0) dy = -dy;
    if (du < 0) du = -du;
    if (dv < 0) dv = -dv;
    return dy * 48 + du * 7 + dv * 6;
}

inline bool eq565(uint16_t a, uint16_t b) {
    return df565(a, b) < 1200;
}

inline void xbr3_corner_565(
    uint16_t& n2, uint16_t& n5, uint16_t& n6, uint16_t& n7, uint16_t& n8,
    uint16_t pe, uint16_t pi, uint16_t ph, uint16_t pf,
    uint16_t pg, uint16_t pc, uint16_t pd, uint16_t pb,
    uint16_t pi5, uint16_t ph5, uint16_t pi4, uint16_t pf4
) {
    if (pe == pf || pe == ph) return;
    int e = df565(pe, pc) + df565(pe, pg) + df565(pi, ph5) + df565(pi, pf4) + 4 * df565(ph, pf);
    int i = df565(ph, pd) + df565(pf, pb) + df565(pe, pi5) + df565(pe, pi4) + 4 * df565(pe, pi);
    if (e >= i) return;

    bool ex = (!eq565(pf, pb) && !eq565(pf, pc))
           || (!eq565(ph, pd) && !eq565(ph, pg))
           || (eq565(pe, pi) && ((!eq565(pf, pf4) && !eq565(pf, pi4)) || (!eq565(ph, ph5) && !eq565(ph, pi5))))
           || eq565(pe, pg) || eq565(pe, pc);
    if (!ex) return;

    uint16_t px = (df565(pe, pf) <= df565(pe, ph)) ? pf : ph;
    int ke = df565(pf, pg);
    int ki = df565(ph, pc);
    bool left = (ke * 2 <= ki) && (pe != pg) && (pd != pg);
    bool up   = (ke >= ki * 2) && (pe != pc) && (pb != pc);

    if (left && up) {
        n7 = mix75_565(n7, px);
        n6 = mix25_565(n6, px);
        n5 = n7;
        n2 = n6;
        n8 = px;
    } else if (left) {
        n7 = mix75_565(n7, px);
        n5 = mix25_565(n5, px);
        n6 = mix25_565(n6, px);
        n8 = px;
    } else if (up) {
        n5 = mix75_565(n5, px);
        n7 = mix25_565(n7, px);
        n2 = mix25_565(n2, px);
        n8 = px;
    } else {
        n8 = mix50_565(n8, px);
    }
}

void upscale_3x_strip_565(
    const uint16_t* pad, int padStride,
    uint16_t* dst, int dstStride,
    int w, int yStart, int yEnd
) {
    for (int y = yStart; y < yEnd; ++y) {
        const uint16_t* rM2 = pad + (y + 0) * padStride + 2;
        const uint16_t* rM1 = pad + (y + 1) * padStride + 2;
        const uint16_t* r0  = pad + (y + 2) * padStride + 2;
        const uint16_t* rP1 = pad + (y + 3) * padStride + 2;
        const uint16_t* rP2 = pad + (y + 4) * padStride + 2;

        uint16_t* out0 = dst + (y * 3 + 0) * dstStride;
        uint16_t* out1 = dst + (y * 3 + 1) * dstStride;
        uint16_t* out2 = dst + (y * 3 + 2) * dstStride;

        for (int x = 0; x < w; ++x) {
            uint16_t E = r0[x];
            uint16_t B = rM1[x];
            uint16_t D = r0[x - 1];
            uint16_t F = r0[x + 1];
            uint16_t H = rP1[x];

            int ox = x * 3;
            if (E == B && E == D && E == F && E == H) {
                out0[ox] = E; out0[ox + 1] = E; out0[ox + 2] = E;
                out1[ox] = E; out1[ox + 1] = E; out1[ox + 2] = E;
                out2[ox] = E; out2[ox + 1] = E; out2[ox + 2] = E;
                continue;
            }

            uint16_t A1 = rM2[x - 1], B1 = rM2[x], C1 = rM2[x + 1];
            uint16_t A0 = rM1[x - 2], A  = rM1[x - 1], C = rM1[x + 1], C4 = rM1[x + 2];
            uint16_t D0 = r0[x - 2],  F4 = r0[x + 2];
            uint16_t G0 = rP1[x - 2], G  = rP1[x - 1], I = rP1[x + 1], I4 = rP1[x + 2];
            uint16_t G5 = rP2[x - 1], H5 = rP2[x], I5 = rP2[x + 1];

            uint16_t e0 = E, e1 = E, e2 = E;
            uint16_t e3 = E, e4 = E, e5 = E;
            uint16_t e6 = E, e7 = E, e8 = E;

            xbr3_corner_565(e2, e5, e6, e7, e8, E, I, H, F, G, C, D, B, I5, H5, I4, F4);
            xbr3_corner_565(e0, e3, e8, e7, e6, E, G, D, H, A, I, B, F, G0, D0, G5, H5);
            xbr3_corner_565(e6, e3, e2, e1, e0, E, A, B, D, C, G, F, H, A1, B1, A0, D0);
            xbr3_corner_565(e8, e5, e0, e1, e2, E, C, F, B, I, A, H, D, C4, F4, C1, B1);

            out0[ox] = e0; out0[ox + 1] = e1; out0[ox + 2] = e2;
            out1[ox] = e3; out1[ox + 1] = e4; out1[ox + 2] = e5;
            out2[ox] = e6; out2[ox + 1] = e7; out2[ox + 2] = e8;
        }
    }
}

// --- XRGB8888 helpers ---
inline uint16_t to565(uint32_t c) {
    return static_cast<uint16_t>(((c >> 8) & 0xF800u) | ((c >> 5) & 0x07E0u) | ((c >> 3) & 0x001Fu));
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
    return df565(to565(a), to565(b));
}

inline bool eq888(uint32_t a, uint32_t b) {
    return df888(a, b) < 1200;
}

inline void xbr3_corner_888(
    uint32_t& n2, uint32_t& n5, uint32_t& n6, uint32_t& n7, uint32_t& n8,
    uint32_t pe, uint32_t pi, uint32_t ph, uint32_t pf,
    uint32_t pg, uint32_t pc, uint32_t pd, uint32_t pb,
    uint32_t pi5, uint32_t ph5, uint32_t pi4, uint32_t pf4
) {
    if (pe == pf || pe == ph) return;
    int e = df888(pe, pc) + df888(pe, pg) + df888(pi, ph5) + df888(pi, pf4) + 4 * df888(ph, pf);
    int i = df888(ph, pd) + df888(pf, pb) + df888(pe, pi5) + df888(pe, pi4) + 4 * df888(pe, pi);
    if (e >= i) return;

    bool ex = (!eq888(pf, pb) && !eq888(pf, pc))
           || (!eq888(ph, pd) && !eq888(ph, pg))
           || (eq888(pe, pi) && ((!eq888(pf, pf4) && !eq888(pf, pi4)) || (!eq888(ph, ph5) && !eq888(ph, pi5))))
           || eq888(pe, pg) || eq888(pe, pc);
    if (!ex) return;

    uint32_t px = (df888(pe, pf) <= df888(pe, ph)) ? pf : ph;
    int ke = df888(pf, pg);
    int ki = df888(ph, pc);
    bool left = (ke * 2 <= ki) && (pe != pg) && (pd != pg);
    bool up   = (ke >= ki * 2) && (pe != pc) && (pb != pc);

    if (left && up) {
        n7 = mix75_888(n7, px);
        n6 = mix25_888(n6, px);
        n5 = n7;
        n2 = n6;
        n8 = px;
    } else if (left) {
        n7 = mix75_888(n7, px);
        n5 = mix25_888(n5, px);
        n6 = mix25_888(n6, px);
        n8 = px;
    } else if (up) {
        n5 = mix75_888(n5, px);
        n7 = mix25_888(n7, px);
        n2 = mix25_888(n2, px);
        n8 = px;
    } else {
        n8 = mix50_888(n8, px);
    }
}

void upscale_3x_strip_888(
    const uint32_t* pad, int padStride,
    uint32_t* dst, int dstStride,
    int w, int yStart, int yEnd
) {
    for (int y = yStart; y < yEnd; ++y) {
        const uint32_t* rM2 = pad + (y + 0) * padStride + 2;
        const uint32_t* rM1 = pad + (y + 1) * padStride + 2;
        const uint32_t* r0  = pad + (y + 2) * padStride + 2;
        const uint32_t* rP1 = pad + (y + 3) * padStride + 2;
        const uint32_t* rP2 = pad + (y + 4) * padStride + 2;

        uint32_t* out0 = dst + (y * 3 + 0) * dstStride;
        uint32_t* out1 = dst + (y * 3 + 1) * dstStride;
        uint32_t* out2 = dst + (y * 3 + 2) * dstStride;

        for (int x = 0; x < w; ++x) {
            uint32_t E = r0[x];
            uint32_t B = rM1[x];
            uint32_t D = r0[x - 1];
            uint32_t F = r0[x + 1];
            uint32_t H = rP1[x];

            int ox = x * 3;
            if (E == B && E == D && E == F && E == H) {
                out0[ox] = E; out0[ox + 1] = E; out0[ox + 2] = E;
                out1[ox] = E; out1[ox + 1] = E; out1[ox + 2] = E;
                out2[ox] = E; out2[ox + 1] = E; out2[ox + 2] = E;
                continue;
            }

            uint32_t A1 = rM2[x - 1], B1 = rM2[x], C1 = rM2[x + 1];
            uint32_t A0 = rM1[x - 2], A  = rM1[x - 1], C = rM1[x + 1], C4 = rM1[x + 2];
            uint32_t D0 = r0[x - 2],  F4 = r0[x + 2];
            uint32_t G0 = rP1[x - 2], G  = rP1[x - 1], I = rP1[x + 1], I4 = rP1[x + 2];
            uint32_t G5 = rP2[x - 1], H5 = rP2[x], I5 = rP2[x + 1];

            uint32_t e0 = E, e1 = E, e2 = E;
            uint32_t e3 = E, e4 = E, e5 = E;
            uint32_t e6 = E, e7 = E, e8 = E;

            xbr3_corner_888(e2, e5, e6, e7, e8, E, I, H, F, G, C, D, B, I5, H5, I4, F4);
            xbr3_corner_888(e0, e3, e8, e7, e6, E, G, D, H, A, I, B, F, G0, D0, G5, H5);
            xbr3_corner_888(e6, e3, e2, e1, e0, E, A, B, D, C, G, F, H, A1, B1, A0, D0);
            xbr3_corner_888(e8, e5, e0, e1, e2, E, C, F, B, I, A, H, D, C4, F4, C1, B1);

            out0[ox] = e0; out0[ox + 1] = e1; out0[ox + 2] = e2;
            out1[ox] = e3; out1[ox + 1] = e4; out1[ox + 2] = e5;
            out2[ox] = e6; out2[ox + 1] = e7; out2[ox + 2] = e8;
        }
    }
}

// ============================================================================
// Persistent Multi-Core Worker Pool
// ============================================================================
class StripPool {
public:
    StripPool() {
        unsigned hw = std::thread::hardware_concurrency();
        totalThreads_ = static_cast<int>(std::clamp(hw, 2u, 4u));
        int workerCount = totalThreads_ - 1;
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

    template <typename Fn>
    void parallelRows(int height, Fn&& fn) {
        if (height < 32 || totalThreads_ <= 1) {
            fn(0, height);
            return;
        }
        int slices = std::min(totalThreads_, height / 16);
        if (slices <= 1) {
            fn(0, height);
            return;
        }
        {
            std::lock_guard<std::mutex> lk(mu_);
            task_ = [&](int tid) {
                int y0 = (height * tid) / slices;
                int y1 = (height * (tid + 1)) / slices;
                fn(y0, y1);
            };
            activeSlices_ = slices;
            remaining_ = slices - 1;
            generation_++;
        }
        cvStart_.notify_all();
        // Run slice 0 on calling thread while workers process 1..slices-1
        task_(0);
        std::unique_lock<std::mutex> lk(mu_);
        cvDone_.wait(lk, [this]() { return remaining_ == 0; });
    }

private:
    void workerLoop(int tid) {
        uint64_t seenGen = 0;
        while (true) {
            std::function<void(int)> localTask;
            bool shouldRun = false;
            {
                std::unique_lock<std::mutex> lk(mu_);
                cvStart_.wait(lk, [&]() { return stop_ || generation_ != seenGen; });
                if (stop_) return;
                seenGen = generation_;
                if (tid < activeSlices_) {
                    localTask = task_;
                    shouldRun = true;
                }
            }
            if (shouldRun) {
                localTask(tid);
                std::lock_guard<std::mutex> lk(mu_);
                if (--remaining_ == 0) {
                    cvDone_.notify_one();
                }
            }
        }
    }

    int totalThreads_ = 4;
    std::vector<std::thread> workers_;
    std::mutex mu_;
    std::condition_variable cvStart_;
    std::condition_variable cvDone_;
    std::function<void(int)> task_;
    uint64_t generation_ = 0;
    int activeSlices_ = 0;
    int remaining_ = 0;
    bool stop_ = false;
};

// ============================================================================
// Proxy State Forwarding to Real Core
// ============================================================================
struct ProxyState {
    void* handle = nullptr;
    retro_environment_t hostEnv = nullptr;
    retro_video_refresh_t hostVideo = nullptr;

    // Resolved real core symbols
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

    enum retro_pixel_format srcPixelFormat = RETRO_PIXEL_FORMAT_0RGB1555;
    bool upscale3x = true;
    int frameCounter = 0;

    std::vector<uint16_t> pad565;
    std::vector<uint16_t> out565;
    std::vector<uint32_t> pad888;
    std::vector<uint32_t> out888;
    StripPool* pool = nullptr;
};

ProxyState g_state;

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
        g_state.upscale3x = (std::strcmp(v.value, "3x") == 0);
    }
}

bool proxy_environment(unsigned cmd, void* data) {
    if (cmd == RETRO_ENVIRONMENT_SET_PIXEL_FORMAT && data != nullptr) {
        auto fmt = *static_cast<enum retro_pixel_format*>(data);
        g_state.srcPixelFormat = fmt;
        enum retro_pixel_format hostFmt =
            (fmt == RETRO_PIXEL_FORMAT_XRGB8888) ? RETRO_PIXEL_FORMAT_XRGB8888 : RETRO_PIXEL_FORMAT_RGB565;
        return g_state.hostEnv ? g_state.hostEnv(cmd, &hostFmt) : true;
    }
    if ((cmd == RETRO_ENVIRONMENT_SET_GEOMETRY || cmd == RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO) && data != nullptr) {
        if (cmd == RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO) {
            auto av = *static_cast<struct retro_system_av_info*>(data);
            if (av.geometry.aspect_ratio <= 0.0f && av.geometry.base_height > 0) {
                av.geometry.aspect_ratio = static_cast<float>(av.geometry.base_width) / static_cast<float>(av.geometry.base_height);
            }
            if (g_state.upscale3x) {
                av.geometry.base_width *= 3;
                av.geometry.base_height *= 3;
            }
            av.geometry.max_width *= 3;
            av.geometry.max_height *= 3;
            return g_state.hostEnv ? g_state.hostEnv(cmd, &av) : false;
        } else {
            auto geom = *static_cast<struct retro_game_geometry*>(data);
            if (geom.aspect_ratio <= 0.0f && geom.base_height > 0) {
                geom.aspect_ratio = static_cast<float>(geom.base_width) / static_cast<float>(geom.base_height);
            }
            if (g_state.upscale3x) {
                geom.base_width *= 3;
                geom.base_height *= 3;
            }
            geom.max_width *= 3;
            geom.max_height *= 3;
            return g_state.hostEnv ? g_state.hostEnv(cmd, &geom) : false;
        }
    }
    return g_state.hostEnv ? g_state.hostEnv(cmd, data) : false;
}

void proxy_video_refresh(const void* data, unsigned width, unsigned height, size_t pitch) {
    if (!g_state.hostVideo) return;
    if (data == nullptr || width == 0 || height == 0) {
        g_state.hostVideo(data, width, height, pitch);
        return;
    }

    if (!g_state.upscale3x || width > 640 || height > 480) {
        if (g_state.srcPixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
            // Convert safely to RGB565 into reusable out565 without mutating core memory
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
    const int ps = w + 4;
    const int outW = w * 3;
    const int outH = h * 3;

    if (g_state.srcPixelFormat == RETRO_PIXEL_FORMAT_XRGB8888) {
        g_state.pad888.resize(static_cast<size_t>(ps) * (h + 4));
        g_state.out888.resize(static_cast<size_t>(outW) * outH);
        uint32_t* pad = g_state.pad888.data();
        const uint8_t* srcBytes = static_cast<const uint8_t*>(data);

        for (int y = 0; y < h; ++y) {
            const uint32_t* row = reinterpret_cast<const uint32_t*>(srcBytes + y * pitch);
            uint32_t* dstRow = pad + (y + 2) * ps;
            std::memcpy(dstRow + 2, row, static_cast<size_t>(w) * 4);
            dstRow[0] = dstRow[1] = dstRow[2];
            dstRow[w + 2] = dstRow[w + 3] = dstRow[w + 1];
        }
        std::memcpy(pad + 0 * ps, pad + 2 * ps, static_cast<size_t>(ps) * 4);
        std::memcpy(pad + 1 * ps, pad + 2 * ps, static_cast<size_t>(ps) * 4);
        std::memcpy(pad + (h + 2) * ps, pad + (h + 1) * ps, static_cast<size_t>(ps) * 4);
        std::memcpy(pad + (h + 3) * ps, pad + (h + 1) * ps, static_cast<size_t>(ps) * 4);

        uint32_t* out = g_state.out888.data();
        if (g_state.pool) {
            g_state.pool->parallelRows(h, [&](int y0, int y1) {
                upscale_3x_strip_888(pad, ps, out, outW, w, y0, y1);
            });
        } else {
            upscale_3x_strip_888(pad, ps, out, outW, w, 0, h);
        }
        g_state.hostVideo(out, static_cast<unsigned>(outW), static_cast<unsigned>(outH), static_cast<size_t>(outW) * 4);
    } else {
        g_state.pad565.resize(static_cast<size_t>(ps) * (h + 4));
        g_state.out565.resize(static_cast<size_t>(outW) * outH);
        uint16_t* pad = g_state.pad565.data();
        const uint8_t* srcBytes = static_cast<const uint8_t*>(data);
        const bool is1555 = (g_state.srcPixelFormat == RETRO_PIXEL_FORMAT_0RGB1555);

        for (int y = 0; y < h; ++y) {
            const uint16_t* row = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
            uint16_t* dstRow = pad + (y + 2) * ps;
            if (is1555) {
                for (int x = 0; x < w; ++x) dstRow[2 + x] = conv_1555_to_565(row[x]);
            } else {
                std::memcpy(dstRow + 2, row, static_cast<size_t>(w) * 2);
            }
            dstRow[0] = dstRow[1] = dstRow[2];
            dstRow[w + 2] = dstRow[w + 3] = dstRow[w + 1];
        }
        std::memcpy(pad + 0 * ps, pad + 2 * ps, static_cast<size_t>(ps) * 2);
        std::memcpy(pad + 1 * ps, pad + 2 * ps, static_cast<size_t>(ps) * 2);
        std::memcpy(pad + (h + 2) * ps, pad + (h + 1) * ps, static_cast<size_t>(ps) * 2);
        std::memcpy(pad + (h + 3) * ps, pad + (h + 1) * ps, static_cast<size_t>(ps) * 2);

        uint16_t* out = g_state.out565.data();
        if (g_state.pool) {
            g_state.pool->parallelRows(h, [&](int y0, int y1) {
                upscale_3x_strip_565(pad, ps, out, outW, w, y0, y1);
            });
        } else {
            upscale_3x_strip_565(pad, ps, out, outW, w, 0, h);
        }
        g_state.hostVideo(out, static_cast<unsigned>(outW), static_cast<unsigned>(outH), static_cast<size_t>(outW) * 2);
    }
}

void ensure_core_loaded() {
    if (g_state.handle != nullptr) return;
    ensure_yuv_lut();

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

    g_state.handle = dlopen(corePath.c_str(), RTLD_LOCAL | RTLD_LAZY);
    if (!g_state.handle) {
        // Fallback to basename in case full path had permission quirks
        auto slash = corePath.rfind('/');
        if (slash != std::string::npos) {
            std::string base = corePath.substr(slash + 1);
            g_state.handle = dlopen(base.c_str(), RTLD_LOCAL | RTLD_LAZY);
        }
    }
    if (!g_state.handle) {
        LOGE("Failed to dlopen %s: %s", corePath.c_str(), dlerror());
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
    if (g_state.set_input_state && g_state.pendingInputState) g_state.set_input_state(g_state.pendingInputState);

    if (!g_state.pool) {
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
    ensure_core_loaded();
    if (g_state.init) g_state.init();
}

void retro_deinit(void) {
    if (g_state.deinit) g_state.deinit();
    delete g_state.pool;
    g_state.pool = nullptr;
    if (g_state.handle) {
        dlclose(g_state.handle);
    }
    g_state = ProxyState{};
}

void retro_get_system_info(struct retro_system_info* info) {
    ensure_core_loaded();
    if (g_state.get_system_info && info) {
        g_state.get_system_info(info);
    } else if (info) {
        info->library_name = "IGRUXA Upscaler";
        info->library_version = "1.0";
        info->valid_extensions = "nes|bin|md|gen|smd";
        info->need_fullpath = false;
        info->block_extract = false;
    }
}

void retro_get_system_av_info(struct retro_system_av_info* info) {
    if (!g_state.get_system_av_info || !info) return;
    g_state.get_system_av_info(info);
    if (info->geometry.aspect_ratio <= 0.0f && info->geometry.base_height > 0) {
        info->geometry.aspect_ratio =
            static_cast<float>(info->geometry.base_width) / static_cast<float>(info->geometry.base_height);
    }
    refresh_upscale_mode();
    if (g_state.upscale3x) {
        info->geometry.base_width *= 3;
        info->geometry.base_height *= 3;
    }
    info->geometry.max_width *= 3;
    info->geometry.max_height *= 3;
}

void retro_set_controller_port_device(unsigned port, unsigned device) {
    if (g_state.set_controller_port_device) g_state.set_controller_port_device(port, device);
}

void retro_reset(void) {
    if (g_state.reset) g_state.reset();
}

void retro_run(void) {
    refresh_upscale_mode();
    if (g_state.run) g_state.run();
}

size_t retro_serialize_size(void) {
    return g_state.serialize_size ? g_state.serialize_size() : 0;
}

bool retro_serialize(void* data, size_t size) {
    return g_state.serialize ? g_state.serialize(data, size) : false;
}

bool retro_unserialize(const void* data, size_t size) {
    return g_state.unserialize ? g_state.unserialize(data, size) : false;
}

void retro_cheat_reset(void) {
    if (g_state.cheat_reset) g_state.cheat_reset();
}

void retro_cheat_set(unsigned index, bool enabled, const char* code) {
    if (g_state.cheat_set) g_state.cheat_set(index, enabled, code);
}

bool retro_load_game(const struct retro_game_info* game) {
    ensure_core_loaded();
    return g_state.load_game ? g_state.load_game(game) : false;
}

void retro_unload_game(void) {
    if (g_state.unload_game) g_state.unload_game();
}

void* retro_get_memory_data(unsigned id) {
    return g_state.get_memory_data ? g_state.get_memory_data(id) : nullptr;
}

size_t retro_get_memory_size(unsigned id) {
    return g_state.get_memory_size ? g_state.get_memory_size(id) : 0;
}

} // extern "C"
