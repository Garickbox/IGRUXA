#ifndef HOST_TEST
#include "hal_md.h"
#include "art_data.h"

#define VDP_DATA_32 ((volatile uint32_t *)0x00C00000)
#define VDP_DATA_16 ((volatile uint16_t *)0x00C00000)
#define VDP_CTRL_32 ((volatile uint32_t *)0x00C00004)
#define VDP_CTRL_16 ((volatile uint16_t *)0x00C00004)

#define IO_DATA1    ((volatile uint8_t *)0x00A10003)
#define IO_CTRL1    ((volatile uint8_t *)0x00A10009)

extern void _enable_irqs(void);

volatile uint32_t vblank_count = 0;

typedef struct {
    int16_t y;
    uint8_t size;
    uint8_t link;
    uint16_t attr;
    int16_t x;
} MdSprite;

static MdSprite sat_buf[80];
static uint8_t sat_count = 0;
static uint16_t hscroll_buf[224 * 2];
static uint16_t cram_shadow[64];
static uint8_t cram_dirty = 0;
static int16_t vscroll_a = 0;
static int16_t vscroll_b = 0;

static inline void vdp_set_vram_write(uint16_t addr) {
    *VDP_CTRL_32 = ((uint32_t)(0x4000u | (addr & 0x3FFFu)) << 16) | ((uint32_t)(addr >> 14) & 3u);
}

static inline void vdp_set_vsram_write(uint16_t addr) {
    *VDP_CTRL_32 = ((uint32_t)(0x4000u | (addr & 0x3FFFu)) << 16) | 0x0010u | ((uint32_t)(addr >> 14) & 3u);
}

static void vdp_dma_ram(uint16_t target_addr, const void *src_ram, uint16_t words, uint16_t cmd_hi) {
    uint32_t src = ((uint32_t)(uintptr_t)src_ram) >> 1;
    *VDP_CTRL_16 = 0x8F02u;
    *VDP_CTRL_16 = 0x9300u | (words & 0xFFu);
    *VDP_CTRL_16 = 0x9400u | ((words >> 8) & 0xFFu);
    *VDP_CTRL_16 = 0x9500u | (src & 0xFFu);
    *VDP_CTRL_16 = 0x9600u | ((src >> 8) & 0xFFu);
    *VDP_CTRL_16 = 0x9700u | ((src >> 16) & 0x7Fu);
    *VDP_CTRL_16 = cmd_hi | (target_addr & 0x3FFFu);
    *VDP_CTRL_16 = 0x0080u | ((target_addr >> 14) & 3u);
}

void hal_init(void) {
    (void)*VDP_CTRL_16;
    /* Standard H40 320x224, 64x32 planes, per-scanline HScroll, display OFF during init */
    static const uint16_t init_regs[19] = {
        0x8004u, /* Reg 00: 9-bit Mega Drive palette mode */
        0x8134u, /* Reg 01: VBlank IRQ ON, DMA ON, Mode 5 (Display OFF) */
        0x8230u, /* Reg 02: Plane A = 0xC000 */
        0x832Cu, /* Reg 03: Window  = 0xB000 */
        0x8407u, /* Reg 04: Plane B = 0xE000 */
        0x8578u, /* Reg 05: SAT     = 0xF000 */
        0x8600u, /* Reg 06 */
        0x8700u, /* Reg 07: Backdrop Pal 0 Color 0 */
        0x8800u, /* Reg 08 */
        0x8900u, /* Reg 09 */
        0x8AFFu, /* Reg 0A: HInt counter */
        0x8B03u, /* Reg 0B: Full VScroll, Per-Scanline HScroll */
        0x8C81u, /* Reg 0C: H40 320px */
        0x8D3Du, /* Reg 0D: HScroll Table = 0xF400 */
        0x8E00u, /* Reg 0E */
        0x8F02u, /* Reg 0F: Auto-inc = 2 */
        0x9001u, /* Reg 10: Plane Size 64x32 */
        0x9100u, /* Reg 11: Window X = 0 */
        0x9200u  /* Reg 12: Window Y = 0 (off) */
    };
    for (uint8_t i = 0; i < 19; i++) {
        *VDP_CTRL_16 = init_regs[i];
    }

    /* Clear entire 64KB VRAM */
    *VDP_CTRL_16 = 0x8F02u;
    vdp_set_vram_write(0x0000u);
    for (uint16_t i = 0; i < 16384u; i++) {
        *VDP_DATA_32 = 0u;
    }

    for (uint16_t i = 0; i < 448; i++) hscroll_buf[i] = 0;
    for (uint8_t i = 0; i < 64; i++) cram_shadow[i] = 0;
    cram_dirty = 1;
    hal_spr_clear();

    /* Configure Joypad Port 1 (TH output) */
    *IO_CTRL1 = 0x40u;
    *IO_DATA1 = 0x40u;

    _enable_irqs();
}

void hal_display_on(uint8_t on) {
    *VDP_CTRL_16 = on ? 0x8174u : 0x8134u;
}

void hal_set_window_rows(uint8_t rows) {
    *VDP_CTRL_16 = 0x9200u | (rows & 0x1Fu);
}

void hal_load_tiles(uint16_t start_tile, const uint32_t (*tiles)[8], uint16_t count) {
    *VDP_CTRL_16 = 0x8F02u;
    vdp_set_vram_write((uint16_t)(start_tile * 32u));
    for (uint16_t i = 0; i < count; i++) {
        const uint32_t *t = tiles[i];
        *VDP_DATA_32 = t[0];
        *VDP_DATA_32 = t[1];
        *VDP_DATA_32 = t[2];
        *VDP_DATA_32 = t[3];
        *VDP_DATA_32 = t[4];
        *VDP_DATA_32 = t[5];
        *VDP_DATA_32 = t[6];
        *VDP_DATA_32 = t[7];
    }
}

void hal_set_palette(uint8_t pal_idx, const uint16_t colors[16]) {
    uint8_t base = (uint8_t)((pal_idx & 3u) * 16u);
    for (uint8_t i = 0; i < 16; i++) {
        cram_shadow[base + i] = colors[i];
    }
    cram_dirty = 1;
}

void hal_clear_plane(uint16_t vram_base) {
    *VDP_CTRL_16 = 0x8F02u;
    vdp_set_vram_write(vram_base);
    for (uint16_t i = 0; i < 2048u; i++) {
        *VDP_DATA_16 = 0u;
    }
}

void hal_set_tile(uint16_t vram_base, uint8_t col, uint8_t row, uint16_t tile_attr) {
    uint16_t addr = (uint16_t)(vram_base + ((((uint16_t)(row & 31u) * 64u) + (col & 63u)) * 2u));
    *VDP_CTRL_16 = 0x8F02u;
    vdp_set_vram_write(addr);
    *VDP_DATA_16 = tile_attr;
}

void hal_write_col_plane_a(uint8_t col_mod64, uint8_t start_row, const uint16_t *attrs, uint8_t count) {
    uint16_t addr = (uint16_t)(VDP_VRAM_PLANEA + ((((uint16_t)start_row * 64u) + (col_mod64 & 63u)) * 2u));
    *VDP_CTRL_16 = 0x8F80u; /* +128 bytes = 1 row down */
    vdp_set_vram_write(addr);
    for (uint8_t i = 0; i < count; i++) {
        *VDP_DATA_16 = attrs[i];
    }
    *VDP_CTRL_16 = 0x8F02u;
}

void hal_write_text(uint16_t vram_base, uint8_t col, uint8_t row, uint8_t pal, uint8_t prio, const char *str) {
    uint16_t addr = (uint16_t)(vram_base + ((((uint16_t)(row & 31u) * 64u) + (col & 63u)) * 2u));
    *VDP_CTRL_16 = 0x8F02u;
    vdp_set_vram_write(addr);
    while (*str) {
        uint8_t ch = (uint8_t)(*str++);
        if (ch >= 'a' && ch <= 'z') ch = (uint8_t)(ch - 'a' + 'A');
        uint16_t tidx = (ch < 128) ? font_ascii_tile[ch] : TILE_BLANK;
        *VDP_DATA_16 = TILE_ATTR(pal, prio, 0, 0, tidx);
    }
}

void hal_spr_clear(void) {
    sat_count = 0;
}

void hal_spr_add(int16_t x, int16_t y, uint8_t size_code, uint16_t attr) {
    if (sat_count >= 80) return;
    if (x < -32 || x >= 320 || y < -32 || y >= 224) return;
    MdSprite *s = &sat_buf[sat_count];
    s->y = (int16_t)(y + 128);
    s->size = size_code;
    s->link = 0;
    s->attr = attr;
    s->x = (int16_t)(x + 128);
    sat_count++;
}

void hal_set_scroll(int16_t ax, int16_t ay, int16_t bx, int16_t by, uint8_t parallax_mode) {
    vscroll_a = ay;
    vscroll_b = by;
    uint16_t ua = (uint16_t)(-ax);
    if (!parallax_mode) {
        uint16_t ub = (uint16_t)(-bx);
        for (uint16_t line = 0; line < 224; line++) {
            hscroll_buf[line * 2] = ua;
            hscroll_buf[line * 2 + 1] = ub;
        }
    } else {
        uint16_t b_far = (uint16_t)(-(bx >> 2));
        uint16_t b_mid = (uint16_t)(-(bx >> 1));
        uint16_t b_near = (uint16_t)(-((bx * 3) >> 2));
        for (uint16_t line = 0; line < 24; line++) {
            hscroll_buf[line * 2] = 0;
            hscroll_buf[line * 2 + 1] = 0;
        }
        for (uint16_t line = 24; line < 92; line++) {
            hscroll_buf[line * 2] = ua;
            hscroll_buf[line * 2 + 1] = b_far;
        }
        for (uint16_t line = 92; line < 164; line++) {
            hscroll_buf[line * 2] = ua;
            hscroll_buf[line * 2 + 1] = b_mid;
        }
        for (uint16_t line = 164; line < 224; line++) {
            hscroll_buf[line * 2] = ua;
            hscroll_buf[line * 2 + 1] = b_near;
        }
    }
}

static inline void io_delay(void) {
    __asm__ volatile ("nop; nop; nop; nop; nop; nop");
}

uint16_t hal_read_pad(void) {
    uint8_t d1, d2, d3, d4;
    *IO_DATA1 = 0x40u; io_delay(); d1 = *IO_DATA1; /* TH=1: x,1,C,B,R,L,D,U */
    *IO_DATA1 = 0x00u; io_delay(); d2 = *IO_DATA1; /* TH=0: x,0,Start,A,0,0,D,U */
    *IO_DATA1 = 0x40u; io_delay();
    *IO_DATA1 = 0x00u; io_delay();
    *IO_DATA1 = 0x40u; io_delay();
    *IO_DATA1 = 0x00u; io_delay(); d3 = *IO_DATA1; /* TH=0 cycle 3: bits 3..0 == 0 if 6-btn */
    *IO_DATA1 = 0x40u; io_delay(); d4 = *IO_DATA1; /* TH=1 cycle 4: bits 3..0 = Mode,X,Y,Z */
    *IO_DATA1 = 0x40u;

    uint16_t res = 0;
    if (!(d1 & 0x01u)) res |= BTN_UP;
    if (!(d1 & 0x02u)) res |= BTN_DOWN;
    if (!(d1 & 0x04u)) res |= BTN_LEFT;
    if (!(d1 & 0x08u)) res |= BTN_RIGHT;
    if (!(d1 & 0x10u)) res |= BTN_B;
    if (!(d1 & 0x20u)) res |= BTN_C;
    if (!(d2 & 0x10u)) res |= BTN_A;
    if (!(d2 & 0x20u)) res |= BTN_START;

    if ((d3 & 0x0Fu) == 0u) {
        if (!(d4 & 0x01u)) res |= BTN_Z;
        if (!(d4 & 0x02u)) res |= BTN_Y;
        if (!(d4 & 0x04u)) res |= BTN_X;
        if (!(d4 & 0x08u)) res |= BTN_MODE;
    }
    return res;
}

void hal_wait_vblank(void) {
    uint32_t prev = vblank_count;
    while (vblank_count == prev) {
    }
    (void)*VDP_CTRL_16;
}

void hal_flush_vblank(void) {
    uint8_t upload_sprites = sat_count;
    if (upload_sprites == 0) {
        sat_buf[0].y = 0;
        sat_buf[0].size = 0;
        sat_buf[0].link = 0;
        sat_buf[0].attr = 0;
        sat_buf[0].x = 0;
        upload_sprites = 1;
    } else {
        for (uint8_t i = 0; i < upload_sprites; i++) {
            sat_buf[i].link = (i + 1 < upload_sprites) ? (uint8_t)(i + 1) : 0u;
        }
    }

    vdp_dma_ram(VDP_VRAM_SAT, sat_buf, (uint16_t)(upload_sprites * 4u), 0x4000u);
    vdp_dma_ram(VDP_VRAM_HSCROLL, hscroll_buf, 448u, 0x4000u);

    if (cram_dirty) {
        vdp_dma_ram(0x0000u, cram_shadow, 64u, 0xC000u);
        cram_dirty = 0;
    }

    *VDP_CTRL_16 = 0x8F02u;
    vdp_set_vsram_write(0x0000u);
    *VDP_DATA_16 = (uint16_t)vscroll_a;
    *VDP_DATA_16 = (uint16_t)vscroll_b;
}
#endif
