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
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "IGRUXA_UPSCALE", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "IGRUXA_UPSCALE", __VA_ARGS__)
static std::atomic<JavaVM*> g_androidJavaVm{nullptr};
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    g_androidJavaVm.store(vm, std::memory_order_release);
    return JNI_VERSION_1_6;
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
            GLint prevVao = 0;
            GLint prevArrayBuf = 0;
            GLint prevElemBuf = 0;
            GLint prevUnpackBuf = 0;
            GLint prevProgram = 0;
            GLint prevActiveTex = GL_TEXTURE0;
            GLint prevDrawFbo = 0;
            GLint prevReadFbo = 0;
            GLboolean prevColorMask[4] = {GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE};
            glGetIntegerv(GL_VERTEX_ARRAY_BINDING, &prevVao);
            glGetIntegerv(GL_ARRAY_BUFFER_BINDING, &prevArrayBuf);
            glGetIntegerv(GL_ELEMENT_ARRAY_BUFFER_BINDING, &prevElemBuf);
            glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &prevUnpackBuf);
            glGetIntegerv(GL_CURRENT_PROGRAM, &prevProgram);
            glGetIntegerv(GL_ACTIVE_TEXTURE, &prevActiveTex);
            glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &prevDrawFbo);
            glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &prevReadFbo);
            glGetBooleanv(GL_COLOR_WRITEMASK, prevColorMask);
            const GLboolean wasScissor = glIsEnabled(GL_SCISSOR_TEST);
            const GLboolean wasStencil = glIsEnabled(GL_STENCIL_TEST);
            const GLboolean wasCull = glIsEnabled(GL_CULL_FACE);
            const GLboolean wasBlend = glIsEnabled(GL_BLEND);
            const GLboolean wasDepth = glIsEnabled(GL_DEPTH_TEST);

            // Play! (libplay.so) leaves its present VAO & VBO bound when invoking video_cb;
            // LibretroDroid's Video::renderFrame() passes CPU pointers to glVertexAttribPointer,
            // which fails silently in GLES 3.0 unless VAO and GL_ARRAY_BUFFER are unbound to 0.
            glBindVertexArray(0);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            if (wasScissor) glDisable(GL_SCISSOR_TEST);
            if (wasStencil) glDisable(GL_STENCIL_TEST);
            if (wasCull) glDisable(GL_CULL_FACE);
            if (wasBlend) glDisable(GL_BLEND);
            if (wasDepth) glDisable(GL_DEPTH_TEST);
            glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            glActiveTexture(GL_TEXTURE0);

            g_state.hostVideo(data, width, height, pitch);

            glActiveTexture(static_cast<GLenum>(prevActiveTex));
            glColorMask(prevColorMask[0], prevColorMask[1], prevColorMask[2], prevColorMask[3]);
            if (wasDepth) glEnable(GL_DEPTH_TEST);
            if (wasBlend) glEnable(GL_BLEND);
            if (wasCull) glEnable(GL_CULL_FACE);
            if (wasStencil) glEnable(GL_STENCIL_TEST);
            if (wasScissor) glEnable(GL_SCISSOR_TEST);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, static_cast<GLuint>(prevDrawFbo));
            glBindFramebuffer(GL_READ_FRAMEBUFFER, static_cast<GLuint>(prevReadFbo));
            glUseProgram(static_cast<GLuint>(prevProgram));
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, static_cast<GLuint>(prevUnpackBuf));
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, static_cast<GLuint>(prevElemBuf));
            glBindBuffer(GL_ARRAY_BUFFER, static_cast<GLuint>(prevArrayBuf));
            glBindVertexArray(static_cast<GLuint>(prevVao));
            return;
        }
#endif
        g_state.hostVideo(data, width, height, pitch);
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
        LOGE("Failed to dlopen %s: %s", corePath.c_str(), dlerror());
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
    ensure_core_loaded();
    if (!g_state.init || g_state.coreFailed) return;
    try {
        g_state.init();
    } catch (const std::exception& e) {
        LOGE("Uncaught exception in retro_init: %s", e.what());
        g_state.coreFailed = true;
    } catch (...) {
        LOGE("Uncaught exception in retro_init");
        g_state.coreFailed = true;
    }
}

void retro_deinit(void) {
    if (g_state.deinit) {
        try { g_state.deinit(); } catch (...) {}
    }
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
        try {
            g_state.run();
        } catch (const std::exception& e) {
            LOGE("Uncaught exception in retro_run: %s", e.what());
            g_state.coreFailed = true;
            if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
        } catch (...) {
            LOGE("Uncaught unknown exception in retro_run");
            g_state.coreFailed = true;
            if (g_state.hostEnv) g_state.hostEnv(RETRO_ENVIRONMENT_SHUTDOWN, nullptr);
        }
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
        g_state.coreFailed = true;
        return false;
    } catch (...) {
        LOGE("Uncaught unknown exception in retro_load_game");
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
