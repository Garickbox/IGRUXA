#ifdef HOST_TEST
#include <stdio.h>
#include <assert.h>
#include <string.h>
#include "hal_md.h"
#include "game.h"
#include "art_data.h"
#include "world_data.h"

static uint16_t mock_vram_a[32][64];
static uint16_t mock_vram_b[32][64];
static uint16_t mock_vram_w[32][64];
static uint8_t mock_win_rows = 0;
static uint8_t mock_spr_count = 0;
static uint8_t mock_max_spr = 0;
static uint16_t mock_pad = 0;
static uint8_t mock_track = 0;

void hal_init(void) {
    memset(mock_vram_a, 0, sizeof(mock_vram_a));
    memset(mock_vram_b, 0, sizeof(mock_vram_b));
    memset(mock_vram_w, 0, sizeof(mock_vram_w));
    mock_win_rows = 0;
    mock_spr_count = 0;
}
void hal_display_on(uint8_t on) { (void)on; }
void hal_load_tiles(uint16_t start_tile, const uint32_t (*tiles)[8], uint16_t count) {
    assert(start_tile + count <= 1280);
    (void)tiles;
}
void hal_set_palette(uint8_t pal_idx, const uint16_t colors[16]) {
    assert(pal_idx < 4);
    (void)colors;
}
void hal_set_window_rows(uint8_t rows) { assert(rows <= 28); mock_win_rows = rows; }
void hal_clear_plane(uint16_t vram_base) { (void)vram_base; }
void hal_set_tile(uint16_t vram_base, uint8_t col, uint8_t row, uint16_t tile_attr) {
    assert(col < 64 && row < 32);
    if (vram_base == VDP_VRAM_PLANEA) mock_vram_a[row][col] = tile_attr;
    else if (vram_base == VDP_VRAM_PLANEB) mock_vram_b[row][col] = tile_attr;
    else mock_vram_w[row][col] = tile_attr;
}
void hal_write_col_plane_a(uint8_t col_mod64, uint8_t start_row, const uint16_t *attrs, uint8_t count) {
    assert(col_mod64 < 64 && start_row + count <= 32);
    for (uint8_t i = 0; i < count; i++) mock_vram_a[start_row + i][col_mod64] = attrs[i];
}
void hal_write_text(uint16_t vram_base, uint8_t col, uint8_t row, uint8_t pal, uint8_t prio, const char *str) {
    (void)vram_base; (void)pal; (void)prio;
    assert(row < 32);
    while (*str && col < 64) { col++; str++; }
}
void hal_spr_clear(void) { mock_spr_count = 0; }
void hal_spr_add(int16_t x, int16_t y, uint8_t size_code, uint16_t attr) {
    (void)x; (void)y; (void)size_code; (void)attr;
    if (mock_spr_count < 80) mock_spr_count++;
    if (mock_spr_count > mock_max_spr) mock_max_spr = mock_spr_count;
}
void hal_set_scroll(int16_t ax, int16_t ay, int16_t bx, int16_t by, uint8_t parallax_mode) {
    (void)ax; (void)ay; (void)bx; (void)by; (void)parallax_mode;
}
uint16_t hal_read_pad(void) { return mock_pad; }
void hal_wait_vblank(void) {}
void hal_flush_vblank(void) {}

void audio_init(void) {}
void audio_set_track(uint8_t track) { mock_track = track; }
void audio_sfx(uint8_t sfx_id) { (void)sfx_id; }
void audio_tick(void) {}

static void step_frames(uint16_t pad, int n) {
    for (int i = 0; i < n; i++) {
        game_step(pad);
        game_render();
    }
}

int main(void) {
    GameSnapshot s;
    game_init();
    game_get_snapshot(&s);
    assert(s.state == 0); /* STATE_TITLE */

    /* Press Start -> Dirtmouth */
    step_frames(BTN_START, 1);
    step_frames(0, 10);
    game_get_snapshot(&s);
    assert(s.state == 1 && s.room_id == 0 && s.hp == 5);
    assert(mock_win_rows == 3);

    /* Walk right toward Well curb, jump over it, and drop into Room 1 */
    step_frames(BTN_RIGHT, 175);
    step_frames(BTN_RIGHT | BTN_B, 14);
    step_frames(BTN_RIGHT, 35);
    step_frames(0, 60);
    game_get_snapshot(&s);
    assert(s.room_id == 1); /* Entered Crossroads */

    /* Pause & Resume test */
    step_frames(BTN_START, 1);
    game_get_snapshot(&s);
    assert(s.state == 2);
    step_frames(0, 2);
    step_frames(BTN_START, 1);
    game_get_snapshot(&s);
    assert(s.state == 1);

    /* Test Vengeful Spirit pickup in Room 2 */
    game_debug_warp(2, 12 * 8, 16 * 8);
    step_frames(BTN_LEFT, 25);
    game_get_snapshot(&s);
    assert(s.has_spirit == 1);

    /* Test Greenpath Mothwing Cloak pickup & Dash */
    game_debug_warp(5, 64 * 8, 16 * 8);
    step_frames(BTN_RIGHT, 20);
    game_get_snapshot(&s);
    assert(s.has_dash == 1);
    step_frames(0, 5);
    step_frames(BTN_C | BTN_LEFT, 1);
    step_frames(BTN_LEFT, 12);

    /* Test Mantis Claw pickup & Wall-Jump */
    game_debug_warp(6, 32 * 8, 16 * 8);
    step_frames(BTN_RIGHT, 20);
    game_get_snapshot(&s);
    assert(s.has_claw == 1);

    /* Test False Knight Boss fight -> Victory! */
    game_debug_grant(1, 1, 1);
    game_debug_warp(7, 18 * 8, 19 * 8);
    step_frames(BTN_RIGHT, 40);
    assert(mock_track == TRACK_BOSS);
    for (int f = 0; f < 80; f++) {
        game_get_snapshot(&s);
        if (s.boss_defeated) break;
        if (s.hp <= 2) step_frames(BTN_Y, 30);
        if (s.soul >= 33) step_frames(BTN_RIGHT | BTN_X, 1);
        step_frames(BTN_RIGHT | BTN_A, 1);
        step_frames(0, 16);
    }
    game_get_snapshot(&s);
    printf("Host test completed: state=%d room=%d hp=%d/%d geo=%u boss_defeated=%d max_sprites=%u track=%u\n",
           s.state, s.room_id, s.hp, s.max_hp, s.geo, s.boss_defeated, mock_max_spr, mock_track);
    assert(s.boss_defeated == 1);
    assert(s.state == 3); /* STATE_VICTORY */
    assert(mock_max_spr <= 80);
    return 0;
}
#endif
