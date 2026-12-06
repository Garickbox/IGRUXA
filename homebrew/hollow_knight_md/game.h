#ifndef GAME_H
#define GAME_H

#include <stdint.h>

void game_init(void);
void game_step(uint16_t pad);
void game_render(void);

#ifdef HOST_TEST
typedef struct {
    uint8_t state;
    uint8_t room_id;
    int16_t px, py;
    int8_t hp, max_hp;
    uint8_t soul;
    uint16_t geo;
    uint8_t has_spirit;
    uint8_t has_dash;
    uint8_t has_claw;
    uint8_t boss_defeated;
    uint8_t grubs_mask;
    uint16_t frames;
} GameSnapshot;

void game_get_snapshot(GameSnapshot *out);
void game_debug_grant(uint8_t spirit, uint8_t dash, uint8_t claw);
void game_debug_warp(uint8_t room_id, int16_t px, int16_t py);
#endif

#endif /* GAME_H */
