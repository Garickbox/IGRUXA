#ifndef HAL_MD_H
#define HAL_MD_H

#include <stdint.h>

#define BTN_UP     (1u << 0)
#define BTN_DOWN   (1u << 1)
#define BTN_LEFT   (1u << 2)
#define BTN_RIGHT  (1u << 3)
#define BTN_A      (1u << 4)
#define BTN_B      (1u << 5)
#define BTN_C      (1u << 6)
#define BTN_START  (1u << 7)
#define BTN_X      (1u << 8)
#define BTN_Y      (1u << 9)
#define BTN_Z      (1u << 10)
#define BTN_MODE   (1u << 11)

#define VDP_VRAM_WINDOW  0xB000u
#define VDP_VRAM_PLANEA  0xC000u
#define VDP_VRAM_PLANEB  0xE000u
#define VDP_VRAM_SAT     0xF000u
#define VDP_VRAM_HSCROLL 0xF400u

/* Sprite size codes: ((w_tiles - 1) << 2) | (h_tiles - 1) */
#define SPR_SIZE_1X1 0x00u
#define SPR_SIZE_2X2 0x05u
#define SPR_SIZE_2X3 0x06u
#define SPR_SIZE_3X2 0x09u
#define SPR_SIZE_3X3 0x0Au
#define SPR_SIZE_3X4 0x0Bu

#define TILE_ATTR(pal, prio, vflip, hflip, idx) \
    ((uint16_t)((((prio) & 1u) << 15) | (((pal) & 3u) << 13) | \
    (((vflip) & 1u) << 12) | (((hflip) & 1u) << 11) | ((idx) & 0x7FFu)))

enum {
    SFX_NONE = 0,
    SFX_SLASH,
    SFX_JUMP,
    SFX_DASH,
    SFX_HIT,
    SFX_POGO,
    SFX_GEO,
    SFX_HEAL,
    SFX_FIREBALL,
    SFX_HURT,
    SFX_RELIC,
    SFX_SLAM,
    SFX_BREAK
};

enum {
    TRACK_TITLE = 0,
    TRACK_CROSSROADS = 1,
    TRACK_BOSS = 2,
    TRACK_VICTORY = 3,
    TRACK_SILENT = 4
};

void hal_init(void);
void hal_display_on(uint8_t on);
void hal_load_tiles(uint16_t start_tile, const uint32_t (*tiles)[8], uint16_t count);
void hal_set_palette(uint8_t pal_idx, const uint16_t colors[16]);
void hal_set_window_rows(uint8_t rows);
void hal_clear_plane(uint16_t vram_base);
void hal_set_tile(uint16_t vram_base, uint8_t col, uint8_t row, uint16_t tile_attr);
void hal_write_col_plane_a(uint8_t col_mod64, uint8_t start_row, const uint16_t *attrs, uint8_t count);
void hal_write_text(uint16_t vram_base, uint8_t col, uint8_t row, uint8_t pal, uint8_t prio, const char *str);
void hal_spr_clear(void);
void hal_spr_add(int16_t x, int16_t y, uint8_t size_code, uint16_t attr);
void hal_set_scroll(int16_t ax, int16_t ay, int16_t bx, int16_t by, uint8_t parallax_mode);
uint16_t hal_read_pad(void);
void hal_wait_vblank(void);
void hal_flush_vblank(void);

void audio_init(void);
void audio_set_track(uint8_t track);
void audio_sfx(uint8_t sfx_id);
void audio_tick(void);

#endif /* HAL_MD_H */
