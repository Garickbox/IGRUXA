#include "game.h"
#include "hal_md.h"
#include "art_data.h"
#include "world_data.h"

#define FP_SHIFT 8
#define FP_ONE   256

enum {
    STATE_TITLE = 0,
    STATE_PLAY = 1,
    STATE_PAUSE = 2,
    STATE_VICTORY = 3,
    STATE_GAMEOVER = 4
};

#define MAX_ACTIVE_ENEMIES 8
#define MAX_ACTIVE_GEOS    14
#define MAX_ACTIVE_PROJ    6
#define MAX_ACTIVE_FX      8
#define MAX_CRACK_WALLS    16

typedef struct {
    uint8_t active;
    uint8_t type;
    int32_t x8, y8;
    int16_t vx8, vy8;
    int8_t dir;
    int8_t hp;
    int8_t max_hp;
    uint8_t param;
    uint8_t state;
    uint8_t timer;
    uint8_t hurt_timer;
    uint8_t boss_phase;
    uint8_t hits_to_stagger;
} Enemy;

typedef struct {
    uint8_t active;
    int32_t x8, y8;
    int16_t vx8, vy8;
    uint8_t val;
    uint8_t life;
} GeoCoin;

typedef struct {
    uint8_t active;
    uint8_t is_player;
    uint8_t kind; /* 0=fireball, 1=boss wave, 2=boss rock */
    int32_t x8, y8;
    int16_t vx8, vy8;
    uint8_t life;
} Projectile;

typedef struct {
    uint8_t active;
    int16_t x, y;
    uint8_t timer;
} SparkFx;

typedef struct {
    uint8_t active;
    uint8_t type;
    int16_t x, y;
    uint8_t param;
} PickupObj;

/* Persistent world progression */
static uint8_t game_state = STATE_TITLE;
static uint8_t cur_room = 0;
static uint8_t bench_room = 0;
static int16_t bench_x = 29 * 8;
static int16_t bench_y = 19 * 8;

static int32_t px8, py8;
static int16_t pvx8, pvy8;
static int8_t p_dir = 1;
static int8_t p_hp = 5;
static int8_t p_max_hp = 5;
static uint8_t p_soul = 33;
static uint16_t p_geo = 0;

static uint8_t on_ground = 0;
static uint8_t wall_side = 0; /* -1 left wall, +1 right wall */
static uint8_t coyote_timer = 0;
static uint8_t jump_buf = 0;
static uint8_t invuln_timer = 0;
static int16_t safe_x = 6 * 8;
static int16_t safe_y = 19 * 8;

static uint8_t slash_timer = 0;
static uint8_t slash_cd = 0;
static uint8_t slash_dir = 0; /* 0=right, 1=left, 2=up, 3=down */
static uint8_t slash_hit_done = 0;

static uint8_t dash_timer = 0;
static uint8_t dash_cd = 0;
static uint8_t can_air_dash = 1;
static uint8_t heal_timer = 0;

static uint8_t has_spirit = 0;
static uint8_t has_dash = 0;
static uint8_t has_claw = 0;
static uint8_t has_mask_shard = 0;
static uint8_t boss_defeated = 0;
static uint8_t boss_locked = 0;
static uint8_t grubs_mask = 0;
static uint32_t cracked_mask = 0; /* bit per room/tile hash for smashed walls */

static int16_t cam_x = 0;
static int16_t streamed_col = -999;
static uint8_t shake_timer = 0;
static uint8_t hitstop_timer = 0;
static uint16_t frame_cnt = 0;
static uint16_t prev_pad = 0;

static char banner_msg[40];
static uint16_t banner_timer = 0;
static uint8_t hud_dirty = 1;

static uint8_t room_tiles[ROOM_H][ROOM_W];
static Enemy enemies[MAX_ACTIVE_ENEMIES];
static GeoCoin geos[MAX_ACTIVE_GEOS];
static Projectile projs[MAX_ACTIVE_PROJ];
static SparkFx sparks[MAX_ACTIVE_FX];
static PickupObj pickups[MAX_PICKUPS];

/* Drifting title screen spores */
static int16_t spore_x[16];
static int16_t spore_y[16];
static int8_t  spore_vx[16];

static uint8_t is_solid_code(uint8_t c) {
    return (c == T_STONE || c == T_STONE_TOP || c == T_MOSS_TOP || c == T_CRACK || c == T_GATE);
}

static uint8_t is_oneway_code(uint8_t c) {
    return (c == T_PLAT || c == T_MOSS_PLAT);
}

static uint8_t is_hazard_code(uint8_t c) {
    return (c == T_SPIKE_U || c == T_SPIKE_D || c == T_ACID_TOP || c == T_ACID_FILL);
}

static uint16_t map_tile_vram_attr(uint8_t code, uint8_t col, uint8_t row, uint8_t theme) {
    switch (code) {
        case T_STONE:     return TILE_ATTR(1, 0, 0, 0, TILE_STONE_FILL);
        case T_STONE_TOP: return TILE_ATTR(1, 0, 0, 0, TILE_STONE_TOP);
        case T_MOSS_TOP:  return TILE_ATTR(1, 0, 0, 0, TILE_MOSS_TOP);
        case T_PLAT:      return TILE_ATTR(1, 0, 0, 0, TILE_PLAT_THIN);
        case T_MOSS_PLAT: return TILE_ATTR(1, 0, 0, 0, TILE_MOSS_PLAT);
        case T_CRACK:     return TILE_ATTR(1, 0, 0, 0, TILE_CRACK_WALL);
        case T_SPIKE_U:   return TILE_ATTR(1, 0, 0, 0, TILE_SPIKE_UP);
        case T_SPIKE_D:   return TILE_ATTR(1, 0, 0, 0, TILE_SPIKE_DOWN);
        case T_ACID_TOP:  return TILE_ATTR(2, 0, 0, 0, TILE_ACID_TOP);
        case T_ACID_FILL: return TILE_ATTR(2, 0, 0, 0, TILE_ACID_FILL);
        case T_BENCH_L:   return TILE_ATTR(1, 0, 0, 0, TILE_BENCH_L);
        case T_BENCH_R:   return TILE_ATTR(1, 0, 0, 0, TILE_BENCH_R);
        case T_LAMP_TOP:  return TILE_ATTR(1, 0, 0, 0, TILE_LAMP_TOP);
        case T_LAMP_POST: return TILE_ATTR(1, 0, 0, 0, TILE_LAMP_POST);
        case T_DOOR_L:    return TILE_ATTR(1, 0, 0, 0, TILE_DOOR_ARCH_L);
        case T_DOOR_R:    return TILE_ATTR(1, 0, 0, 0, TILE_DOOR_ARCH_R);
        case T_DOOR_VOID: return TILE_ATTR(1, 0, 0, 0, TILE_DOOR_VOID);
        case T_GATE:      return TILE_ATTR(1, 0, 0, 0, TILE_GATE_BAR);
        case T_PEDESTAL:  return TILE_ATTR(1, 0, 0, 0, TILE_PEDESTAL);
        case T_SIGN:      return TILE_ATTR(1, 0, 0, 0, TILE_SIGN_POST);
        case T_TOTEM:     return TILE_ATTR(1, 0, 0, 0, TILE_TOTEM_HEAD);
        default: (void)col; (void)row; (void)theme; return 0;
    }
}

static void set_banner(const char *txt, uint16_t ticks) {
    uint8_t i = 0;
    while (i < 38 && txt[i]) {
        banner_msg[i] = txt[i];
        i++;
    }
    while (i < 39) banner_msg[i++] = ' ';
    banner_msg[39] = 0;
    banner_timer = ticks;
    hud_dirty = 1;
}

static void format_u16(char *buf, uint16_t val, uint8_t digits) {
    for (int8_t i = (int8_t)(digits - 1); i >= 0; i--) {
        buf[i] = (char)('0' + (val % 10u));
        val /= 10u;
    }
    buf[digits] = 0;
}

static void stream_column(uint8_t col) {
    uint16_t buf[ROOM_H];
    uint8_t theme = world_rooms[cur_room].theme;
    for (uint8_t r = 0; r < ROOM_H; r++) {
        buf[r] = map_tile_vram_attr(room_tiles[r][col], col, r, theme);
    }
    hal_write_col_plane_a((uint8_t)(col & 63u), 3u, buf, ROOM_H);
}

static void draw_parallax_bg(uint8_t theme) {
    hal_clear_plane(VDP_VRAM_PLANEB);
    for (uint8_t c = 0; c < 64; c++) {
        uint8_t bay = c & 7u;
        for (uint8_t r = 3; r < 28; r++) {
            uint16_t attr = 0;
            if (bay == 0 || bay == 7) {
                attr = TILE_ATTR(3, 0, 0, 0, TILE_BG_PILLAR);
            } else if (r == 4 && bay == 1) {
                attr = TILE_ATTR(3, 0, 0, 0, TILE_BG_ARCH_TL);
            } else if (r == 4 && bay == 6) {
                attr = TILE_ATTR(3, 0, 0, 0, TILE_BG_ARCH_TR);
            } else if (r <= 5) {
                attr = TILE_ATTR(3, 0, 0, 0, TILE_BG_BRICK);
            } else if (theme == 1 && (r >= 6 && r <= 11) && (bay == 3 || bay == 4)) {
                attr = TILE_ATTR(3, 0, 0, 0, TILE_BG_VINE);
            } else if (r == 10 && bay == 3) {
                attr = TILE_ATTR(3, 0, 0, 0, TILE_BG_LANTERN);
            } else if (((c * 7u + r * 13u) & 31u) == 5u) {
                attr = TILE_ATTR(3, 0, 0, 0, theme == 1 ? TILE_BG_SPORE : TILE_BG_CRYSTAL);
            } else if (r >= 24) {
                attr = TILE_ATTR(3, 0, 0, 0, TILE_BG_BRICK);
            }
            if (attr) hal_set_tile(VDP_VRAM_PLANEB, c, r, attr);
        }
    }
}

static void spawn_spark(int16_t x, int16_t y, uint8_t dur) {
    for (uint8_t i = 0; i < MAX_ACTIVE_FX; i++) {
        if (!sparks[i].active) {
            sparks[i].active = 1;
            sparks[i].x = x;
            sparks[i].y = y;
            sparks[i].timer = dur;
            return;
        }
    }
}

static void spawn_geo_burst(int16_t x, int16_t y, uint8_t count) {
    for (uint8_t n = 0; n < count; n++) {
        for (uint8_t i = 0; i < MAX_ACTIVE_GEOS; i++) {
            if (!geos[i].active) {
                geos[i].active = 1;
                geos[i].x8 = (int32_t)x << FP_SHIFT;
                geos[i].y8 = (int32_t)y << FP_SHIFT;
                int16_t spread = (int16_t)((((n + frame_cnt) & 3u) - 1) * 140);
                geos[i].vx8 = (int16_t)(spread + ((n & 1u) ? 90 : -90));
                geos[i].vy8 = (int16_t)(-450 - (n & 3u) * 80);
                geos[i].val = 5;
                geos[i].life = 240;
                break;
            }
        }
    }
}

static void draw_hud(void) {
    /* Clear top 3 rows with HUD_BG */
    for (uint8_t r = 0; r < 3; r++) {
        for (uint8_t c = 0; c < 40; c++) {
            hal_set_tile(VDP_VRAM_WINDOW, c, r, TILE_ATTR(0, 1, 0, 0, TILE_HUD_BG));
        }
    }

    /* 2x2 Soul Vessel at col 1..2, row 0..1 */
    uint16_t orb_tl = TILE_HUD_SOUL_0_TL;
    if (p_soul >= 66) orb_tl = TILE_HUD_SOUL_2_TL;
    else if (p_soul >= 33) orb_tl = TILE_HUD_SOUL_1_TL;
    hal_set_tile(VDP_VRAM_WINDOW, 1, 0, TILE_ATTR(0, 1, 0, 0, orb_tl));
    hal_set_tile(VDP_VRAM_WINDOW, 2, 0, TILE_ATTR(0, 1, 0, 0, orb_tl + 1));
    hal_set_tile(VDP_VRAM_WINDOW, 1, 1, TILE_ATTR(0, 1, 0, 0, orb_tl + 2));
    hal_set_tile(VDP_VRAM_WINDOW, 2, 1, TILE_ATTR(0, 1, 0, 0, orb_tl + 3));

    /* 5-6 Shell Masks at col 4.., row 0..1 */
    for (int8_t i = 0; i < p_max_hp; i++) {
        uint8_t mc = (uint8_t)(4 + i * 2);
        uint16_t mt = (i < p_hp) ? TILE_HUD_MASK_FULL_TL : TILE_HUD_MASK_EMPTY_TL;
        hal_set_tile(VDP_VRAM_WINDOW, mc,     0, TILE_ATTR(0, 1, 0, 0, mt));
        hal_set_tile(VDP_VRAM_WINDOW, mc + 1, 0, TILE_ATTR(0, 1, 0, 0, mt + 1));
        hal_set_tile(VDP_VRAM_WINDOW, mc,     1, TILE_ATTR(0, 1, 0, 0, mt + 2));
        hal_set_tile(VDP_VRAM_WINDOW, mc + 1, 1, TILE_ATTR(0, 1, 0, 0, mt + 3));
    }

    /* Geo & Grubs */
    char num[6];
    hal_write_text(VDP_VRAM_WINDOW, 17, 0, 0, 1, "GEO:");
    format_u16(num, p_geo, 4);
    hal_write_text(VDP_VRAM_WINDOW, 21, 0, 0, 1, num);

    uint8_t grub_cnt = (uint8_t)(((grubs_mask >> 0) & 1u) + ((grubs_mask >> 1) & 1u) + ((grubs_mask >> 2) & 1u));
    hal_write_text(VDP_VRAM_WINDOW, 17, 1, 0, 1, "GRUB:0/3");
    hal_set_tile(VDP_VRAM_WINDOW, 22, 1, TILE_ATTR(0, 1, 0, 0, font_ascii_tile[(uint8_t)('0' + grub_cnt)]));

    /* Room Name or Boss Bar */
    hal_write_text(VDP_VRAM_WINDOW, 26, 0, 0, 1, world_rooms[cur_room].name);

    uint8_t boss_active = 0;
    int8_t boss_hp = 0, boss_max = 1;
    if (cur_room == 7 && boss_locked && !boss_defeated) {
        for (uint8_t i = 0; i < MAX_ACTIVE_ENEMIES; i++) {
            if (enemies[i].active && enemies[i].type == EN_BOSS_FK) {
                boss_active = 1;
                boss_hp = enemies[i].hp;
                boss_max = enemies[i].max_hp;
                break;
            }
        }
    }

    if (boss_active) {
        uint8_t filled = (uint8_t)((boss_hp * 12) / (boss_max > 0 ? boss_max : 1));
        if (boss_hp > 0 && filled == 0) filled = 1;
        for (uint8_t i = 0; i < 12; i++) {
            uint16_t bt = (i < filled) ? TILE_BAR_FULL : TILE_BAR_EMPTY;
            hal_set_tile(VDP_VRAM_WINDOW, (uint8_t)(26 + i), 1, TILE_ATTR(0, 1, 0, 0, bt));
        }
    } else {
        hal_write_text(VDP_VRAM_WINDOW, 26, 1, 0, 1, has_spirit ? "SPRT" : "----");
        hal_write_text(VDP_VRAM_WINDOW, 31, 1, 0, 1, has_dash   ? "DASH" : "----");
        hal_write_text(VDP_VRAM_WINDOW, 36, 1, 0, 1, has_claw   ? "CLAW" : "----");
    }

    /* Row 2: Active context message or quick hint */
    if (banner_timer > 0) {
        hal_write_text(VDP_VRAM_WINDOW, 1, 2, 0, 1, banner_msg);
    } else {
        hal_write_text(VDP_VRAM_WINDOW, 1, 2, 0, 1, "B:JUMP  A:NAIL  C:DASH  Y:HEAL  START");
    }
    hud_dirty = 0;
}

static void load_room(uint8_t room_id, int16_t sx, int16_t sy) {
    cur_room = room_id;
    px8 = (int32_t)sx << FP_SHIFT;
    py8 = (int32_t)sy << FP_SHIFT;
    pvx8 = 0;
    pvy8 = 0;
    safe_x = sx;
    safe_y = sy;
    on_ground = 0;
    dash_timer = 0;
    heal_timer = 0;
    slash_timer = 0;
    boss_locked = 0;

    const RoomDef *rm = &world_rooms[room_id];
    for (uint8_t r = 0; r < ROOM_H; r++) {
        for (uint8_t c = 0; c < ROOM_W; c++) {
            uint8_t t = rm->tiles[r][c];
            if (t == T_CRACK && (cracked_mask & (1u << room_id))) {
                t = T_EMPTY;
            }
            room_tiles[r][c] = t;
        }
    }

    for (uint8_t i = 0; i < MAX_ACTIVE_ENEMIES; i++) enemies[i].active = 0;
    for (uint8_t i = 0; i < MAX_ACTIVE_GEOS; i++) geos[i].active = 0;
    for (uint8_t i = 0; i < MAX_ACTIVE_PROJ; i++) projs[i].active = 0;
    for (uint8_t i = 0; i < MAX_ACTIVE_FX; i++) sparks[i].active = 0;

    for (uint8_t i = 0; i < rm->num_enemies && i < MAX_ACTIVE_ENEMIES; i++) {
        const EnemySpawnDef *ed = &rm->enemies[i];
        if (ed->type == EN_GRUB && (grubs_mask & (1u << ed->param))) continue;
        if (ed->type == EN_BOSS_FK && boss_defeated) continue;

        Enemy *e = &enemies[i];
        e->active = 1;
        e->type = ed->type;
        e->x8 = (int32_t)ed->x << FP_SHIFT;
        e->y8 = (int32_t)ed->y << FP_SHIFT;
        e->vx8 = 0;
        e->vy8 = 0;
        e->dir = (ed->type == EN_BOSS_FK) ? -1 : 1;
        e->param = ed->param;
        e->state = 0;
        e->timer = 0;
        e->hurt_timer = 0;
        e->boss_phase = 1;
        e->hits_to_stagger = 8;

        switch (ed->type) {
            case EN_CRAWLID:   e->hp = 2; e->max_hp = 2; break;
            case EN_VENGEFLY:  e->hp = 2; e->max_hp = 2; break;
            case EN_GRUZZER:   e->hp = 3; e->max_hp = 3; e->vx8 = 180; e->vy8 = 150; break;
            case EN_HUSKGUARD: e->hp = 6; e->max_hp = 6; break;
            case EN_GRUB:      e->hp = 1; e->max_hp = 1; break;
            case EN_ELDERBUG:  e->hp = 99; e->max_hp = 99; break;
            case EN_BOSS_FK:   e->hp = 30; e->max_hp = 30; break;
            default:           e->hp = 1; e->max_hp = 1; break;
        }
    }

    for (uint8_t i = 0; i < MAX_PICKUPS; i++) pickups[i].active = 0;
    for (uint8_t i = 0; i < rm->num_pickups && i < MAX_PICKUPS; i++) {
        const PickupDef *pd = &rm->pickups[i];
        uint8_t skip = 0;
        if (pd->type == PK_SPIRIT && has_spirit) skip = 1;
        if (pd->type == PK_DASH && has_dash) skip = 1;
        if (pd->type == PK_CLAW && has_claw) skip = 1;
        if (pd->type == PK_MASKSHARD && has_mask_shard) skip = 1;
        if (skip) continue;
        pickups[i].active = 1;
        pickups[i].type = pd->type;
        pickups[i].x = pd->x;
        pickups[i].y = pd->y;
        pickups[i].param = pd->param;
    }

    cam_x = sx - 160;
    if (cam_x < 0) cam_x = 0;
    if (cam_x > 320) cam_x = 320;
    streamed_col = (int16_t)(cam_x >> 3);

    hal_display_on(0);
    draw_parallax_bg(rm->theme);
    int16_t c_start = streamed_col - 1;
    if (c_start < 0) c_start = 0;
    int16_t c_end = c_start + 44;
    if (c_end > ROOM_W) c_end = ROOM_W;
    for (int16_t c = c_start; c < c_end; c++) {
        stream_column((uint8_t)c);
    }
    hal_set_window_rows(3);
    set_banner(rm->name, 110);
    draw_hud();
    hal_display_on(1);

    if (room_id == 0) audio_set_track(TRACK_TITLE);
    else if (room_id == 7 && !boss_defeated) audio_set_track(TRACK_CROSSROADS);
    else audio_set_track(TRACK_CROSSROADS);
}

static void show_title_screen(void) {
    game_state = STATE_TITLE;
    hal_display_on(0);
    hal_set_window_rows(0);
    hal_clear_plane(VDP_VRAM_PLANEA);
    draw_parallax_bg(0);

    hal_write_text(VDP_VRAM_PLANEA, 11, 5,  0, 1, "HOLLOW KNIGHT");
    hal_write_text(VDP_VRAM_PLANEA, 8,  7,  0, 1, "FORGOTTEN CROSSROADS");
    hal_write_text(VDP_VRAM_PLANEA, 12, 9,  0, 1, "16-BIT EDITION");
    hal_write_text(VDP_VRAM_PLANEA, 10, 16, 0, 1, "PRESS START TO PLAY");
    hal_write_text(VDP_VRAM_PLANEA, 6,  20, 0, 1, "B:JUMP  A:NAIL SLASH");
    hal_write_text(VDP_VRAM_PLANEA, 6,  22, 0, 1, "C:DASH  Y:HEAL  X:FIREBALL");
    hal_write_text(VDP_VRAM_PLANEA, 7,  25, 0, 1, "IGRUXA SEGA PORT 2026");

    for (uint8_t i = 0; i < 16; i++) {
        spore_x[i] = (int16_t)((i * 23) % 312);
        spore_y[i] = (int16_t)((i * 19) % 210);
        spore_vx[i] = (i & 1u) ? 1 : -1;
    }
    hal_set_scroll(0, 0, 0, 0, 0);
    hal_display_on(1);
    audio_set_track(TRACK_TITLE);
}

static void start_new_game(void) {
    p_max_hp = 5;
    p_hp = 5;
    p_soul = 33;
    p_geo = 0;
    p_dir = 1;
    has_spirit = 0;
    has_dash = 0;
    has_claw = 0;
    has_mask_shard = 0;
    boss_defeated = 0;
    grubs_mask = 0;
    cracked_mask = 0;
    bench_room = 0;
    bench_x = 29 * 8;
    bench_y = 19 * 8;
    game_state = STATE_PLAY;
    load_room(0, 6 * 8, 19 * 8);
}

static uint8_t box_hits_solid(int16_t x, int16_t y, int16_t w, int16_t h) {
    int16_t c0 = x >> 3;
    int16_t c1 = (x + w - 1) >> 3;
    int16_t r0 = y >> 3;
    int16_t r1 = (y + h - 1) >> 3;
    for (int16_t r = r0; r <= r1; r++) {
        for (int16_t c = c0; c <= c1; c++) {
            if (c < 0 || c >= ROOM_W || r < 0 || r >= ROOM_H) return 1;
            if (is_solid_code(room_tiles[r][c])) return 1;
        }
    }
    return 0;
}

static uint8_t box_hits_hazard(int16_t x, int16_t y, int16_t w, int16_t h) {
    int16_t c0 = x >> 3;
    int16_t c1 = (x + w - 1) >> 3;
    int16_t r0 = y >> 3;
    int16_t r1 = (y + h - 1) >> 3;
    for (int16_t r = r0; r <= r1; r++) {
        for (int16_t c = c0; c <= c1; c++) {
            if (c < 0 || c >= ROOM_W || r < 0 || r >= ROOM_H) continue;
            if (is_hazard_code(room_tiles[r][c])) return 1;
        }
    }
    return 0;
}

static void smash_crack_walls_in_box(int16_t x, int16_t y, int16_t w, int16_t h) {
    int16_t c0 = x >> 3;
    int16_t c1 = (x + w - 1) >> 3;
    int16_t r0 = y >> 3;
    int16_t r1 = (y + h - 1) >> 3;
    uint8_t broke = 0;
    for (int16_t r = r0; r <= r1; r++) {
        for (int16_t c = c0; c <= c1; c++) {
            if (c < 0 || c >= ROOM_W || r < 0 || r >= ROOM_H) continue;
            if (room_tiles[r][c] == T_CRACK) {
                /* Break entire contiguous crack pillar in room */
                for (uint8_t rr = 0; rr < ROOM_H; rr++) {
                    for (uint8_t cc = 0; cc < ROOM_W; cc++) {
                        if (room_tiles[rr][cc] == T_CRACK) {
                            room_tiles[rr][cc] = T_EMPTY;
                            hal_set_tile(VDP_VRAM_PLANEA, (uint8_t)(cc & 63u), (uint8_t)(rr + 3u), 0);
                        }
                    }
                }
                cracked_mask |= (1u << cur_room);
                broke = 1;
                break;
            }
        }
        if (broke) break;
    }
    if (broke) {
        audio_sfx(SFX_BREAK);
        shake_timer = 8;
        hitstop_timer = 3;
        spawn_spark((int16_t)(x + (w >> 1)), (int16_t)(y + (h >> 1)), 12);
        set_banner("SECRET WALL OPENED!", 100);
    }
}

static void hurt_player(int16_t source_x, uint8_t hazard_respawn) {
    if (invuln_timer > 0) return;
    p_hp--;
    hud_dirty = 1;
    audio_sfx(SFX_HURT);
    shake_timer = 10;
    hitstop_timer = 4;
    invuln_timer = 60;
    dash_timer = 0;
    heal_timer = 0;

    if (p_hp <= 0) {
        p_hp = p_max_hp;
        p_soul = 33;
        p_geo = (uint16_t)((p_geo * 3u) / 4u);
        set_banner("AWAKENED AT BENCH", 120);
        load_room(bench_room, bench_x, bench_y);
        return;
    }

    if (hazard_respawn) {
        px8 = (int32_t)safe_x << FP_SHIFT;
        py8 = (int32_t)safe_y << FP_SHIFT;
        pvx8 = 0;
        pvy8 = 0;
    } else {
        int16_t cur_px = (int16_t)(px8 >> FP_SHIFT);
        pvx8 = (cur_px < source_x) ? -520 : 520;
        pvy8 = -600;
    }
}

static void damage_enemy(Enemy *e, int8_t dmg, int16_t knock_dir_x) {
    if (e->type == EN_ELDERBUG) {
        set_banner("ELDERBUG: FIND SPELLS BELOW!", 120);
        return;
    }
    if (e->type == EN_GRUB) {
        grubs_mask |= (uint8_t)(1u << e->param);
        e->active = 0;
        p_soul = (uint8_t)((p_soul + 33u > 99u) ? 99u : p_soul + 33u);
        spawn_geo_burst((int16_t)(e->x8 >> FP_SHIFT), (int16_t)(e->y8 >> FP_SHIFT), 6);
        audio_sfx(SFX_RELIC);
        set_banner("GRUB RESCUED!", 110);
        hud_dirty = 1;
        return;
    }

    e->hp -= dmg;
    e->hurt_timer = 10;
    hitstop_timer = 3;
    shake_timer = 4;
    p_soul = (uint8_t)((p_soul + 11u > 99u) ? 99u : p_soul + 11u);
    hud_dirty = 1;

    int16_t ex = (int16_t)(e->x8 >> FP_SHIFT);
    int16_t ey = (int16_t)(e->y8 >> FP_SHIFT);
    spawn_spark(ex + 8, ey + 8, 9);

    if (e->type == EN_BOSS_FK) {
        if (e->state != 3) {
            if (e->hits_to_stagger > dmg) e->hits_to_stagger -= dmg;
            else {
                e->hits_to_stagger = 8;
                e->state = 3; /* Stagger! */
                e->timer = 135;
                e->vx8 = 0;
                audio_sfx(SFX_SLAM);
                shake_timer = 12;
                set_banner("FALSE KNIGHT STAGGERED!", 100);
            }
        } else {
            p_soul = (uint8_t)((p_soul + 11u > 99u) ? 99u : p_soul + 11u);
        }
        if (e->hp <= e->max_hp / 2) e->boss_phase = 2;
        if (e->hp <= 0) {
            e->active = 0;
            boss_defeated = 1;
            boss_locked = 0;
            /* Reopen arena gate */
            for (uint8_t r = 18; r <= 21; r++) {
                room_tiles[r][3] = T_EMPTY;
                hal_set_tile(VDP_VRAM_PLANEA, 3, (uint8_t)(r + 3u), 0);
            }
            spawn_geo_burst(ex + 20, ey + 16, 12);
            p_geo += 100;
            audio_sfx(SFX_RELIC);
            audio_set_track(TRACK_VICTORY);
            shake_timer = 18;
            game_state = STATE_VICTORY;
            hal_set_window_rows(28);
            hal_clear_plane(VDP_VRAM_WINDOW);
            hal_write_text(VDP_VRAM_WINDOW, 11, 5,  0, 1, "VICTORY! CITY CREST");
            hal_write_text(VDP_VRAM_WINDOW, 8,  8,  0, 1, "FALSE KNIGHT VANQUISHED!");
            hal_write_text(VDP_VRAM_WINDOW, 8,  11, 0, 1, "YOU EXPLORED CROSSROADS,");
            hal_write_text(VDP_VRAM_WINDOW, 8,  12, 0, 1, "GREENPATH & MANTIS SPIRE.");
            char buf[32];
            hal_write_text(VDP_VRAM_WINDOW, 10, 15, 0, 1, "GEO COLLECTED:");
            format_u16(buf, p_geo, 4);
            hal_write_text(VDP_VRAM_WINDOW, 25, 15, 0, 1, buf);
            uint8_t gc = (uint8_t)(((grubs_mask >> 0) & 1u) + ((grubs_mask >> 1) & 1u) + ((grubs_mask >> 2) & 1u));
            hal_write_text(VDP_VRAM_WINDOW, 10, 17, 0, 1, "GRUBS RESCUED: 0/3");
            hal_set_tile(VDP_VRAM_WINDOW, 25, 17, TILE_ATTR(0, 1, 0, 0, font_ascii_tile[(uint8_t)('0' + gc)]));
            hal_write_text(VDP_VRAM_WINDOW, 7,  21, 0, 1, "PRESS START TO KEEP EXPLORING");
            return;
        }
        audio_sfx(SFX_HIT);
        return;
    }

    if (e->hp <= 0) {
        e->active = 0;
        spawn_geo_burst(ex + 6, ey + 6, (e->type == EN_HUSKGUARD) ? 5 : 2);
        audio_sfx(SFX_HIT);
    } else {
        e->vx8 = (int16_t)(knock_dir_x * 380);
        if (e->type == EN_CRAWLID || e->type == EN_HUSKGUARD) e->vy8 = -260;
        audio_sfx(SFX_HIT);
    }
}

static void open_pause_overlay(void) {
    game_state = STATE_PAUSE;
    hal_set_window_rows(28);
    hal_clear_plane(VDP_VRAM_WINDOW);
    hal_write_text(VDP_VRAM_WINDOW, 13, 3, 0, 1, "HOLLOW KNIGHT");
    hal_write_text(VDP_VRAM_WINDOW, 11, 4, 0, 1, "RELICS AND STATUS");
    hal_write_text(VDP_VRAM_WINDOW, 6, 7, 0, 1, has_spirit     ? "[*] VENGEFUL SPIRIT (X)" : "[ ] VENGEFUL SPIRIT");
    hal_write_text(VDP_VRAM_WINDOW, 6, 9, 0, 1, has_dash       ? "[*] MOTHWING CLOAK  (C)" : "[ ] MOTHWING CLOAK");
    hal_write_text(VDP_VRAM_WINDOW, 6, 11,0, 1, has_claw       ? "[*] MANTIS CLAW (WALL)"  : "[ ] MANTIS CLAW");
    hal_write_text(VDP_VRAM_WINDOW, 6, 13,0, 1, has_mask_shard ? "[*] MASK SHARD (+1 HP)"  : "[ ] MASK SHARD");
    hal_write_text(VDP_VRAM_WINDOW, 6, 15,0, 1, boss_defeated  ? "[*] CITY CREST (BOSS)"   : "[ ] FALSE KNIGHT BOSS");
    hal_write_text(VDP_VRAM_WINDOW, 6, 18,0, 1, "POGO: HOLD DOWN + A ON SPIKES!");
    hal_write_text(VDP_VRAM_WINDOW, 6, 20,0, 1, "HEAL: Y OR DOWN + A ON FLOOR");
    hal_write_text(VDP_VRAM_WINDOW, 6, 23,0, 1, "START: RESUME   C: BENCH WARP");
}

static void close_pause_overlay(void) {
    game_state = STATE_PLAY;
    hal_set_window_rows(3);
    draw_hud();
}

static void update_player(uint16_t pad, uint16_t pressed) {
    if (invuln_timer > 0) invuln_timer--;
    if (slash_cd > 0) slash_cd--;
    if (dash_cd > 0) dash_cd--;
    if (coyote_timer > 0) coyote_timer--;
    if (jump_buf > 0) jump_buf--;

    int16_t px = (int16_t)(px8 >> FP_SHIFT);
    int16_t py = (int16_t)(py8 >> FP_SHIFT);

    /* Bench check (Rest / Save / Full Heal!) */
    const RoomDef *rm = &world_rooms[cur_room];
    if (rm->bench_x > 0 && (pressed & BTN_UP)) {
        if (px + 12 >= rm->bench_x - 8 && px <= rm->bench_x + 24 &&
            py + 20 >= rm->bench_y - 8 && py <= rm->bench_y + 16) {
            bench_room = cur_room;
            bench_x = rm->bench_x;
            bench_y = (int16_t)(rm->bench_y - 16);
            p_hp = p_max_hp;
            if (p_soul < 33) p_soul = 33;
            audio_sfx(SFX_HEAL);
            set_banner("BENCH: SAVED & HEALED!", 110);
            hud_dirty = 1;
        }
    }

    /* Elderbug interaction */
    if (cur_room == 0 && (pressed & BTN_UP) && px >= 15 * 8 && px <= 23 * 8) {
        set_banner("ELDERBUG: DESCEND THE WELL!", 130);
    }

    /* Focus Heal: Y button or Down+A while standing */
    uint8_t want_heal = (uint8_t)((pad & BTN_Y) || ((pad & BTN_DOWN) && (pad & BTN_A) && on_ground));
    if (on_ground && dash_timer == 0 && want_heal && p_soul >= 33 && p_hp < p_max_hp) {
        pvx8 = 0;
        heal_timer++;
        if ((heal_timer & 7u) == 1u) spawn_spark(px + 6, py + 8, 8);
        if (heal_timer >= 26) {
            heal_timer = 0;
            p_soul -= 33;
            p_hp++;
            audio_sfx(SFX_HEAL);
            set_banner("FOCUS: MASK RESTORED!", 70);
            hud_dirty = 1;
        }
        return;
    } else {
        heal_timer = 0;
    }

    /* Dash trigger (C) */
    if (has_dash && (pressed & BTN_C) && !(pad & BTN_UP) && dash_cd == 0 && can_air_dash) {
        if (pad & BTN_LEFT) p_dir = -1;
        else if (pad & BTN_RIGHT) p_dir = 1;
        dash_timer = 11;
        dash_cd = 20;
        if (!on_ground) can_air_dash = 0;
        pvx8 = (int16_t)(p_dir * 1220);
        pvy8 = 0;
        audio_sfx(SFX_DASH);
        spawn_spark(px + 6, py + 10, 7);
    }

    /* Vengeful Spirit Fireball (X, Z, or Up+C for 3-btn) */
    uint8_t want_fire = (uint8_t)((pressed & BTN_X) || (pressed & BTN_Z) || ((pad & BTN_UP) && (pressed & BTN_C)));
    if (has_spirit && want_fire && p_soul >= 33 && dash_timer == 0) {
        for (uint8_t i = 0; i < MAX_ACTIVE_PROJ; i++) {
            if (!projs[i].active) {
                projs[i].active = 1;
                projs[i].is_player = 1;
                projs[i].kind = 0;
                projs[i].x8 = (int32_t)(px + (p_dir > 0 ? 10 : -14)) << FP_SHIFT;
                projs[i].y8 = (int32_t)(py + 2) << FP_SHIFT;
                projs[i].vx8 = (int16_t)(p_dir * 1380);
                projs[i].vy8 = 0;
                projs[i].life = 55;
                p_soul -= 33;
                pvx8 = (int16_t)(-p_dir * 260);
                audio_sfx(SFX_FIREBALL);
                hud_dirty = 1;
                break;
            }
        }
    }

    /* Nail Slash (A) */
    if ((pressed & BTN_A) && slash_cd == 0 && dash_timer == 0) {
        slash_timer = 9;
        slash_cd = 15;
        slash_hit_done = 0;
        if (pad & BTN_UP) slash_dir = 2;
        else if ((pad & BTN_DOWN) && !on_ground) slash_dir = 3;
        else slash_dir = (p_dir > 0) ? 0 : 1;
        audio_sfx(SFX_SLASH);
    }

    /* Horizontal movement */
    if (dash_timer > 0) {
        dash_timer--;
        if ((dash_timer & 3u) == 0u) spawn_spark(px + 6, py + 10, 5);
    } else {
        int16_t target_vx = 0;
        if (pad & BTN_LEFT)  { target_vx = -520; p_dir = -1; }
        if (pad & BTN_RIGHT) { target_vx =  520; p_dir =  1; }
        if (pvx8 < target_vx) {
            pvx8 += 140;
            if (pvx8 > target_vx) pvx8 = target_vx;
        } else if (pvx8 > target_vx) {
            pvx8 -= 140;
            if (pvx8 < target_vx) pvx8 = target_vx;
        }

        if (pressed & BTN_B) jump_buf = 6;

        /* Wall slide check (Mantis Claw) */
        wall_side = 0;
        if (!on_ground && has_claw) {
            if ((pad & BTN_LEFT) && box_hits_solid((int16_t)(px - 1), py + 2, 1, 14)) wall_side = -1;
            else if ((pad & BTN_RIGHT) && box_hits_solid((int16_t)(px + 12), py + 2, 1, 14)) wall_side = 1;
        }

        if (jump_buf > 0) {
            if (coyote_timer > 0) {
                pvy8 = -1120;
                on_ground = 0;
                coyote_timer = 0;
                jump_buf = 0;
                audio_sfx(SFX_JUMP);
            } else if (wall_side != 0) {
                pvy8 = -1080;
                pvx8 = (int16_t)(-wall_side * 680);
                p_dir = (int8_t)(-wall_side);
                jump_buf = 0;
                can_air_dash = 1;
                audio_sfx(SFX_JUMP);
                spawn_spark(px + (wall_side > 0 ? 12 : 0), py + 10, 6);
            }
        }

        if (!(pad & BTN_B) && pvy8 < -420) {
            pvy8 = (int16_t)(pvy8 >> 1);
        }

        pvy8 += 58;
        int16_t max_fall = (wall_side != 0) ? 280 : 1280;
        if (pvy8 > max_fall) pvy8 = max_fall;
    }

    /* Move X + resolve solid walls */
    px8 += pvx8;
    int16_t nx = (int16_t)(px8 >> FP_SHIFT);
    if (box_hits_solid(nx, py, 12, 20)) {
        if (pvx8 > 0) nx = (int16_t)(((nx + 11) & ~7) - 12);
        else if (pvx8 < 0) nx = (int16_t)((nx & ~7) + 8);
        px8 = (int32_t)nx << FP_SHIFT;
        pvx8 = 0;
    }

    /* Move Y + resolve floors/ceilings/one-way platforms */
    int16_t old_bot = (int16_t)(py + 20);
    py8 += pvy8;
    int16_t ny = (int16_t)(py8 >> FP_SHIFT);
    on_ground = 0;
    if (box_hits_solid(nx, ny, 12, 20)) {
        if (pvy8 >= 0) {
            ny = (int16_t)(((ny + 19) & ~7) - 20);
            on_ground = 1;
            coyote_timer = 6;
            can_air_dash = 1;
        } else {
            ny = (int16_t)((ny & ~7) + 8);
        }
        py8 = (int32_t)ny << FP_SHIFT;
        pvy8 = 0;
    } else if (pvy8 >= 0) {
        /* One-way platforms */
        int16_t new_bot = (int16_t)(ny + 20);
        int16_t pr = (int16_t)(new_bot >> 3);
        int16_t old_r = (int16_t)((old_bot - 1) >> 3);
        if (pr != old_r && pr >= 0 && pr < ROOM_H) {
            int16_t c0 = nx >> 3;
            int16_t c1 = (nx + 11) >> 3;
            for (int16_t c = c0; c <= c1; c++) {
                if (c >= 0 && c < ROOM_W && is_oneway_code(room_tiles[pr][c])) {
                    ny = (int16_t)((pr << 3) - 20);
                    py8 = (int32_t)ny << FP_SHIFT;
                    pvy8 = 0;
                    on_ground = 1;
                    coyote_timer = 6;
                    can_air_dash = 1;
                    break;
                }
            }
        }
    }

    /* Save safe ground anchor (when on solid non-hazard floor) */
    if (on_ground && !box_hits_hazard(nx, (int16_t)(ny + 1), 12, 20)) {
        safe_x = nx;
        safe_y = ny;
    }

    /* Active Slash Hitbox check */
    if (slash_timer > 0) {
        slash_timer--;
        int16_t sx, sy, sw, sh;
        if (slash_dir == 0)      { sx = nx + 10; sy = py;      sw = 24; sh = 18; }
        else if (slash_dir == 1) { sx = nx - 22; sy = py;      sw = 24; sh = 18; }
        else if (slash_dir == 2) { sx = nx - 2;  sy = py - 22; sw = 16; sh = 24; }
        else                     { sx = nx - 2;  sy = py + 16; sw = 16; sh = 24; }

        if (!slash_hit_done) {
            smash_crack_walls_in_box(sx, sy, sw, sh);

            /* Soul Totem hit */
            int16_t tc0 = sx >> 3, tc1 = (sx + sw - 1) >> 3;
            int16_t tr0 = sy >> 3, tr1 = (sy + sh - 1) >> 3;
            for (int16_t r = tr0; r <= tr1 && !slash_hit_done; r++) {
                for (int16_t c = tc0; c <= tc1; c++) {
                    if (c >= 0 && c < ROOM_W && r >= 0 && r < ROOM_H && room_tiles[r][c] == T_TOTEM) {
                        p_soul = (uint8_t)((p_soul + 22u > 99u) ? 99u : p_soul + 22u);
                        slash_hit_done = 1;
                        audio_sfx(SFX_POGO);
                        spawn_spark((int16_t)(c * 8 + 4), (int16_t)(r * 8 + 4), 8);
                        hud_dirty = 1;
                        break;
                    }
                }
            }

            /* Enemies hit */
            for (uint8_t i = 0; i < MAX_ACTIVE_ENEMIES; i++) {
                Enemy *e = &enemies[i];
                if (!e->active) continue;
                int16_t ex = (int16_t)(e->x8 >> FP_SHIFT);
                int16_t ey = (int16_t)(e->y8 >> FP_SHIFT);
                int16_t ew = (e->type == EN_BOSS_FK) ? 44 : (e->type == EN_HUSKGUARD ? 22 : 16);
                int16_t eh = (e->type == EN_BOSS_FK) ? 30 : (e->type == EN_HUSKGUARD ? 22 : 16);
                if (sx < ex + ew && sx + sw > ex && sy < ey + eh && sy + sh > ey) {
                    slash_hit_done = 1;
                    int16_t kd = (slash_dir == 1) ? -1 : ((slash_dir == 0) ? 1 : p_dir);
                    damage_enemy(e, 1, kd);
                    if (slash_dir == 3) {
                        pvy8 = -1050;
                        can_air_dash = 1;
                        audio_sfx(SFX_POGO);
                    } else if (slash_dir == 0 || slash_dir == 1) {
                        pvx8 = (int16_t)(-kd * 280);
                    }
                    break;
                }
            }

            /* Pogo bounce off floor spikes! */
            if (!slash_hit_done && slash_dir == 3 && box_hits_hazard(sx, sy, sw, sh)) {
                slash_hit_done = 1;
                pvy8 = -1080;
                can_air_dash = 1;
                audio_sfx(SFX_POGO);
                spawn_spark(nx + 6, ny + 22, 7);
            }
        }
    }

    /* Hazard collision (spikes & acid) */
    if (box_hits_hazard(nx + 2, ny + 2, 8, 16)) {
        hurt_player(nx, 1);
        return;
    }

    /* Pickups / Relics */
    for (uint8_t i = 0; i < MAX_PICKUPS; i++) {
        PickupObj *p = &pickups[i];
        if (!p->active) continue;
        if (nx < p->x + 16 && nx + 12 > p->x && ny < p->y + 16 && ny + 20 > p->y) {
            p->active = 0;
            audio_sfx(SFX_RELIC);
            spawn_spark(p->x + 8, p->y + 8, 14);
            if (p->type == PK_SPIRIT) {
                has_spirit = 1;
                p_soul = 99;
                set_banner("GOT VENGEFUL SPIRIT (X/UP+C)!", 140);
            } else if (p->type == PK_DASH) {
                has_dash = 1;
                set_banner("GOT MOTHWING CLOAK DASH (C)!", 140);
            } else if (p->type == PK_CLAW) {
                has_claw = 1;
                set_banner("GOT MANTIS CLAW WALL-JUMP!", 140);
            } else if (p->type == PK_MASKSHARD) {
                has_mask_shard = 1;
                p_max_hp = 6;
                p_hp = p_max_hp;
                set_banner("MASK SHARD: MAX HP = 6!", 140);
            } else if (p->type == PK_GEO_CACHE) {
                spawn_geo_burst(p->x + 8, p->y + 8, (uint8_t)(p->param / 5u));
                set_banner("FOUND GEO CACHE!", 90);
            }
            hud_dirty = 1;
        }
    }

    /* Boss Arena Lock-In Trigger (Room 7) */
    if (cur_room == 7 && !boss_defeated && !boss_locked && nx > 22 * 8) {
        boss_locked = 1;
        for (uint8_t r = 18; r <= 21; r++) {
            room_tiles[r][3] = T_GATE;
            hal_set_tile(VDP_VRAM_PLANEA, 3, (uint8_t)(r + 3u), TILE_ATTR(1, 0, 0, 0, TILE_GATE_BAR));
        }
        audio_set_track(TRACK_BOSS);
        audio_sfx(SFX_SLAM);
        shake_timer = 10;
        set_banner("FALSE KNIGHT!", 120);
        hud_dirty = 1;
    }

    /* Door Transitions */
    for (uint8_t i = 0; i < rm->num_doors; i++) {
        const DoorDef *d = &rm->doors[i];
        if (nx + 12 > d->x && nx < d->x + d->w && ny + 20 > d->y && ny < d->y + d->h) {
            load_room(d->to_room, d->spawn_x, d->spawn_y);
            return;
        }
    }

    /* Smooth horizontal camera look-ahead */
    int16_t target_cam = (int16_t)(nx - 148 + p_dir * 20);
    if (target_cam < 0) target_cam = 0;
    if (target_cam > 320) target_cam = 320;
    cam_x += (int16_t)((target_cam - cam_x) >> 2);

    int16_t new_col = (int16_t)(cam_x >> 3);
    while (streamed_col < new_col) {
        streamed_col++;
        int16_t c = streamed_col + 42;
        if (c >= 0 && c < ROOM_W) stream_column((uint8_t)c);
    }
    while (streamed_col > new_col) {
        streamed_col--;
        int16_t c = streamed_col - 1;
        if (c >= 0 && c < ROOM_W) stream_column((uint8_t)c);
    }
}

static void update_enemies_and_fx(void) {
    int16_t px = (int16_t)(px8 >> FP_SHIFT);
    int16_t py = (int16_t)(py8 >> FP_SHIFT);

    for (uint8_t i = 0; i < MAX_ACTIVE_ENEMIES; i++) {
        Enemy *e = &enemies[i];
        if (!e->active) continue;
        if (e->hurt_timer > 0) e->hurt_timer--;
        e->timer++;

        int16_t ex = (int16_t)(e->x8 >> FP_SHIFT);
        int16_t ey = (int16_t)(e->y8 >> FP_SHIFT);

        switch (e->type) {
            case EN_CRAWLID: {
                if (e->hurt_timer == 0) e->vx8 = (int16_t)(e->dir * 190);
                e->vy8 += 45;
                if (e->vy8 > 800) e->vy8 = 800;
                e->x8 += e->vx8;
                int16_t nx = (int16_t)(e->x8 >> FP_SHIFT);
                if (box_hits_solid(nx, ey, 16, 14) || !box_hits_solid((int16_t)(nx + (e->dir > 0 ? 14 : 0)), (int16_t)(ey + 16), 2, 2)) {
                    e->dir = (int8_t)(-e->dir);
                    e->x8 -= e->vx8;
                }
                e->y8 += e->vy8;
                int16_t ny = (int16_t)(e->y8 >> FP_SHIFT);
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), ny, 16, 16)) {
                    ny = (int16_t)(((ny + 15) & ~7) - 16);
                    e->y8 = (int32_t)ny << FP_SHIFT;
                    e->vy8 = 0;
                }
                break;
            }
            case EN_VENGEFLY: {
                if (e->hurt_timer == 0) {
                    int16_t dx = px - ex;
                    int16_t dy = py - ey;
                    if (dx > -130 && dx < 130 && dy > -90 && dy < 90) {
                        e->dir = (dx >= 0) ? 1 : -1;
                        e->vx8 = (dx > 4) ? 260 : ((dx < -4) ? -260 : 0);
                        e->vy8 = (dy > 4) ? 190 : ((dy < -4) ? -190 : 0);
                    } else {
                        e->vx8 = (int16_t)(e->dir * 160);
                        e->vy8 = (e->timer & 32u) ? 70 : -70;
                    }
                }
                e->x8 += e->vx8;
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), ey, 16, 16)) {
                    e->x8 -= e->vx8;
                    e->dir = (int8_t)(-e->dir);
                }
                e->y8 += e->vy8;
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), (int16_t)(e->y8 >> FP_SHIFT), 16, 16)) {
                    e->y8 -= e->vy8;
                }
                break;
            }
            case EN_GRUZZER: {
                e->x8 += e->vx8;
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), ey, 16, 16)) {
                    e->x8 -= e->vx8;
                    e->vx8 = (int16_t)(-e->vx8);
                }
                e->y8 += e->vy8;
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), (int16_t)(e->y8 >> FP_SHIFT), 16, 16)) {
                    e->y8 -= e->vy8;
                    e->vy8 = (int16_t)(-e->vy8);
                }
                break;
            }
            case EN_HUSKGUARD: {
                int16_t dx = px - ex;
                if (e->state == 0) {
                    if (dx > -100 && dx < 100) {
                        e->dir = (dx >= 0) ? 1 : -1;
                        e->vx8 = (int16_t)(e->dir * 210);
                        if (dx > -36 && dx < 36 && e->timer > 40) {
                            e->state = 1;
                            e->timer = 0;
                            e->vx8 = 0;
                        }
                    } else {
                        e->vx8 = 0;
                    }
                } else if (e->state == 1) {
                    e->vx8 = 0;
                    if (e->timer == 22) {
                        audio_sfx(SFX_SLAM);
                        shake_timer = 5;
                    }
                    if (e->timer > 42) {
                        e->state = 0;
                        e->timer = 0;
                    }
                }
                e->vy8 += 50;
                e->x8 += e->vx8;
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), ey, 22, 22)) e->x8 -= e->vx8;
                e->y8 += e->vy8;
                int16_t ny = (int16_t)(e->y8 >> FP_SHIFT);
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), ny, 22, 22)) {
                    ny = (int16_t)(((ny + 21) & ~7) - 22);
                    e->y8 = (int32_t)ny << FP_SHIFT;
                    e->vy8 = 0;
                }
                break;
            }
            case EN_BOSS_FK: {
                if (!boss_locked) break;
                int16_t dx = px - (ex + 16);
                if (e->state == 3) {
                    /* Staggered vulnerable */
                    if (e->timer == 0) {
                        e->state = 0;
                        e->timer = 0;
                    }
                } else if (e->state == 0) {
                    /* Approach / Choose attack */
                    e->dir = (dx >= 0) ? 1 : -1;
                    e->vx8 = (int16_t)(e->dir * (e->boss_phase == 2 ? 320 : 240));
                    uint8_t wait = (e->boss_phase == 2) ? 34 : 50;
                    if (e->timer > wait) {
                        e->timer = 0;
                        e->vx8 = 0;
                        e->state = (uint8_t)(((frame_cnt & 1u) == 0u || (dx > -90 && dx < 90)) ? 1 : 2);
                        if (e->state == 2) {
                            /* Big Leap */
                            e->vy8 = -1150;
                            e->vx8 = (int16_t)(e->dir * 620);
                        }
                    }
                } else if (e->state == 1) {
                    /* Mace Slam */
                    e->vx8 = 0;
                    if (e->timer == 22) {
                        audio_sfx(SFX_SLAM);
                        shake_timer = 10;
                        /* Spawn Ground Shockwave */
                        for (uint8_t p = 0; p < MAX_ACTIVE_PROJ; p++) {
                            if (!projs[p].active) {
                                projs[p].active = 1;
                                projs[p].is_player = 0;
                                projs[p].kind = 1;
                                projs[p].x8 = (int32_t)(ex + (e->dir > 0 ? 36 : -4)) << FP_SHIFT;
                                projs[p].y8 = (int32_t)(20 * 8) << FP_SHIFT;
                                projs[p].vx8 = (int16_t)(e->dir * (e->boss_phase == 2 ? 840 : 680));
                                projs[p].vy8 = 0;
                                projs[p].life = 90;
                                break;
                            }
                        }
                        /* Phase 2: falling ceiling rocks! */
                        if (e->boss_phase == 2) {
                            for (uint8_t r = 0; r < 2; r++) {
                                for (uint8_t p = 0; p < MAX_ACTIVE_PROJ; p++) {
                                    if (!projs[p].active) {
                                        projs[p].active = 1;
                                        projs[p].is_player = 0;
                                        projs[p].kind = 2;
                                        int16_t rx = (int16_t)(120 + ((frame_cnt * 37 + r * 190) % 380));
                                        projs[p].x8 = (int32_t)rx << FP_SHIFT;
                                        projs[p].y8 = (int32_t)(24) << FP_SHIFT;
                                        projs[p].vx8 = 0;
                                        projs[p].vy8 = 360;
                                        projs[p].life = 110;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                    if (e->timer > 42) {
                        e->state = 0;
                        e->timer = 0;
                    }
                } else if (e->state == 2) {
                    /* Airborne Leap Slam */
                    if (e->vy8 == 0 && e->timer > 8) {
                        audio_sfx(SFX_SLAM);
                        shake_timer = 10;
                        e->state = 0;
                        e->timer = 0;
                        e->vx8 = 0;
                    }
                }
                e->vy8 += 48;
                if (e->vy8 > 1100) e->vy8 = 1100;
                e->x8 += e->vx8;
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), ey, 44, 30)) {
                    e->x8 -= e->vx8;
                    e->vx8 = 0;
                }
                e->y8 += e->vy8;
                int16_t ny = (int16_t)(e->y8 >> FP_SHIFT);
                if (box_hits_solid((int16_t)(e->x8 >> FP_SHIFT), ny, 44, 30)) {
                    ny = (int16_t)(((ny + 29) & ~7) - 30);
                    e->y8 = (int32_t)ny << FP_SHIFT;
                    e->vy8 = 0;
                }
                break;
            }
            default:
                break;
        }

        /* Player contact damage */
        if (e->active && e->type != EN_ELDERBUG && e->type != EN_GRUB && !(e->type == EN_BOSS_FK && e->state == 3)) {
            int16_t cex = (int16_t)(e->x8 >> FP_SHIFT);
            int16_t cey = (int16_t)(e->y8 >> FP_SHIFT);
            int16_t cw = (e->type == EN_BOSS_FK) ? 40 : (e->type == EN_HUSKGUARD ? 20 : 14);
            int16_t ch = (e->type == EN_BOSS_FK) ? 28 : (e->type == EN_HUSKGUARD ? 20 : 14);
            if (px < cex + cw && px + 12 > cex && py < cey + ch && py + 20 > cey) {
                hurt_player(cex + (cw >> 1), 0);
            }
        }
    }

    /* Projectiles (Fireball, Boss Wave, Ceiling Rocks) */
    for (uint8_t i = 0; i < MAX_ACTIVE_PROJ; i++) {
        Projectile *pr = &projs[i];
        if (!pr->active) continue;
        if (pr->life == 0) { pr->active = 0; continue; }
        pr->life--;
        pr->x8 += pr->vx8;
        pr->y8 += pr->vy8;
        if (pr->kind == 2) pr->vy8 += 24;

        int16_t rx = (int16_t)(pr->x8 >> FP_SHIFT);
        int16_t ry = (int16_t)(pr->y8 >> FP_SHIFT);

        if (pr->is_player) {
            smash_crack_walls_in_box(rx, ry, 20, 14);
            if (box_hits_solid(rx, ry, 20, 14)) {
                spawn_spark(rx + 8, ry + 8, 8);
                pr->active = 0;
                continue;
            }
            for (uint8_t j = 0; j < MAX_ACTIVE_ENEMIES; j++) {
                Enemy *e = &enemies[j];
                if (!e->active) continue;
                int16_t ex = (int16_t)(e->x8 >> FP_SHIFT);
                int16_t ey = (int16_t)(e->y8 >> FP_SHIFT);
                int16_t ew = (e->type == EN_BOSS_FK) ? 44 : 18;
                int16_t eh = (e->type == EN_BOSS_FK) ? 30 : 18;
                if (rx < ex + ew && rx + 20 > ex && ry < ey + eh && ry + 14 > ey) {
                    damage_enemy(e, 3, (pr->vx8 >= 0) ? 1 : -1);
                    pr->active = 0;
                    break;
                }
            }
        } else {
            if (box_hits_solid(rx, ry, 14, 14)) {
                spawn_spark(rx + 7, ry + 7, 7);
                pr->active = 0;
                continue;
            }
            if (px < rx + 14 && px + 12 > rx && py < ry + 14 && py + 20 > ry) {
                hurt_player(rx + 7, 0);
                pr->active = 0;
            }
        }
    }

    /* Geo Coins */
    for (uint8_t i = 0; i < MAX_ACTIVE_GEOS; i++) {
        GeoCoin *g = &geos[i];
        if (!g->active) continue;
        if (g->life == 0) { g->active = 0; continue; }
        g->life--;
        g->vy8 += 35;
        if (g->vy8 > 700) g->vy8 = 700;
        g->x8 += g->vx8;
        int16_t gx = (int16_t)(g->x8 >> FP_SHIFT);
        int16_t gy = (int16_t)(g->y8 >> FP_SHIFT);
        if (box_hits_solid(gx, gy, 8, 8)) {
            g->x8 -= g->vx8;
            g->vx8 = (int16_t)(-g->vx8 >> 1);
        }
        g->y8 += g->vy8;
        gy = (int16_t)(g->y8 >> FP_SHIFT);
        if (box_hits_solid((int16_t)(g->x8 >> FP_SHIFT), gy, 8, 8)) {
            gy = (int16_t)(((gy + 7) & ~7) - 8);
            g->y8 = (int32_t)gy << FP_SHIFT;
            g->vy8 = (int16_t)(-g->vy8 >> 1);
            g->vx8 = (int16_t)(g->vx8 >> 1);
        }
        gx = (int16_t)(g->x8 >> FP_SHIFT);
        if (px < gx + 10 && px + 14 > gx && py < gy + 10 && py + 22 > gy) {
            p_geo += g->val;
            g->active = 0;
            audio_sfx(SFX_GEO);
            hud_dirty = 1;
        }
    }

    /* Sparks */
    for (uint8_t i = 0; i < MAX_ACTIVE_FX; i++) {
        if (sparks[i].active) {
            if (sparks[i].timer > 0) sparks[i].timer--;
            if (sparks[i].timer == 0) sparks[i].active = 0;
        }
    }
}

void game_init(void) {
    hal_init();
    for (uint8_t p = 0; p < 4; p++) {
        hal_set_palette(p, md_palettes[p]);
    }
    hal_load_tiles(0, vram_tiles, TOTAL_VRAM_TILES);
    audio_init();
    show_title_screen();
}

void game_step(uint16_t pad) {
    uint16_t pressed = (uint16_t)(pad & (uint16_t)(~prev_pad));
    prev_pad = pad;
    frame_cnt++;

    if (game_state == STATE_TITLE) {
        for (uint8_t i = 0; i < 16; i++) {
            spore_y[i]--;
            if (spore_y[i] < -8) spore_y[i] = 224;
            if ((frame_cnt & 3u) == 0u) spore_x[i] += spore_vx[i];
        }
        if (pressed & (BTN_START | BTN_A | BTN_B | BTN_C)) {
            audio_sfx(SFX_RELIC);
            start_new_game();
        }
        return;
    }

    if (game_state == STATE_PAUSE) {
        if (pressed & BTN_START) {
            close_pause_overlay();
        } else if (pressed & BTN_C) {
            close_pause_overlay();
            p_hp = p_max_hp;
            load_room(bench_room, bench_x, bench_y);
        }
        return;
    }

    if (game_state == STATE_VICTORY) {
        if (pressed & BTN_START) {
            close_pause_overlay();
        }
        return;
    }

    if (pressed & BTN_START) {
        open_pause_overlay();
        return;
    }

    if (banner_timer > 0) {
        banner_timer--;
        if (banner_timer == 0) hud_dirty = 1;
    }
    if (shake_timer > 0) shake_timer--;

    if (hitstop_timer > 0) {
        hitstop_timer--;
        return;
    }

    update_player(pad, pressed);
    update_enemies_and_fx();
    if (hud_dirty && game_state == STATE_PLAY) {
        draw_hud();
    }
}

void game_render(void) {
    hal_spr_clear();

    if (game_state == STATE_TITLE) {
        /* Heroic Knight portrait sprite at center + drifting spores */
        hal_spr_add(148, 96, SPR_SIZE_3X3, TILE_ATTR(0, 1, 0, 0, SPR_KNIGHT_IDLE));
        for (uint8_t i = 0; i < 16; i++) {
            hal_spr_add(spore_x[i], spore_y[i], SPR_SIZE_2X2, TILE_ATTR(0, 0, 0, 0, SPR_SPARK));
        }
        hal_set_scroll(0, 0, (int16_t)(frame_cnt >> 2), 0, 0);
        return;
    }

    if (game_state == STATE_PAUSE || game_state == STATE_VICTORY) {
        hal_set_scroll(cam_x, -24, cam_x, -24, 0);
        return;
    }

    int16_t shake_x = (shake_timer > 0) ? ((shake_timer & 1u) ? 2 : -2) : 0;
    int16_t shake_y = (shake_timer > 0) ? ((shake_timer & 2u) ? 2 : -2) : 0;
    int16_t scroll_x = (int16_t)(cam_x + shake_x);
    /* Room row 0 is placed at Plane A row 3 (24 px down), so vscroll = -24 + 24? Wait:
       Screen line 24 draws Plane A line (24 + vscroll). We want Plane A row 3 (line 24) at screen line 24 -> vscroll = 0!! */
    hal_set_scroll(scroll_x, shake_y, cam_x, 0, 1);

    /* Draw Knight */
    int16_t px = (int16_t)(px8 >> FP_SHIFT) - scroll_x;
    int16_t py = (int16_t)((py8 >> FP_SHIFT) + 24 + shake_y);
    if (invuln_timer == 0 || (invuln_timer & 2u)) {
        uint16_t k_tile = SPR_KNIGHT_IDLE;
        if (heal_timer > 0) k_tile = SPR_KNIGHT_HEAL;
        else if (dash_timer > 0) k_tile = SPR_KNIGHT_DASH;
        else if (!on_ground) k_tile = SPR_KNIGHT_JUMP;
        else if (pvx8 > 80 || pvx8 < -80) k_tile = ((frame_cnt >> 3) & 1u) ? SPR_KNIGHT_RUN1 : SPR_KNIGHT_RUN2;

        uint8_t hflip = (p_dir < 0) ? 1u : 0u;
        hal_spr_add((int16_t)(px - 6), (int16_t)(py - 4), SPR_SIZE_3X3, TILE_ATTR(0, 1, 0, hflip, k_tile));
    }

    /* Draw Nail Slash Arc */
    if (slash_timer > 0) {
        if (slash_dir == 0) {
            hal_spr_add((int16_t)(px + 10), (int16_t)(py + 1), SPR_SIZE_3X2, TILE_ATTR(0, 1, 0, 0, SPR_SLASH_H));
        } else if (slash_dir == 1) {
            hal_spr_add((int16_t)(px - 22), (int16_t)(py + 1), SPR_SIZE_3X2, TILE_ATTR(0, 1, 0, 1, SPR_SLASH_H));
        } else if (slash_dir == 2) {
            hal_spr_add((int16_t)(px - 2), (int16_t)(py - 22), SPR_SIZE_2X3, TILE_ATTR(0, 1, 0, 0, SPR_SLASH_V));
        } else {
            hal_spr_add((int16_t)(px - 2), (int16_t)(py + 16), SPR_SIZE_2X3, TILE_ATTR(0, 1, 1, 0, SPR_SLASH_V));
        }
    }

    /* Draw Pickups */
    for (uint8_t i = 0; i < MAX_PICKUPS; i++) {
        if (!pickups[i].active) continue;
        int16_t rx = (int16_t)(pickups[i].x - scroll_x);
        int16_t ry = (int16_t)(pickups[i].y + 24 + ((frame_cnt & 16u) ? -1 : 0));
        uint16_t pt = (pickups[i].type == PK_GEO_CACHE) ? SPR_GEO1 : SPR_RELIC1;
        uint8_t sz = (pickups[i].type == PK_GEO_CACHE) ? SPR_SIZE_1X1 : SPR_SIZE_2X2;
        hal_spr_add(rx, ry, sz, TILE_ATTR(0, 0, 0, 0, pt));
    }

    /* Draw Enemies */
    for (uint8_t i = 0; i < MAX_ACTIVE_ENEMIES; i++) {
        Enemy *e = &enemies[i];
        if (!e->active) continue;
        int16_t sx = (int16_t)((e->x8 >> FP_SHIFT) - scroll_x);
        int16_t sy = (int16_t)((e->y8 >> FP_SHIFT) + 24 + shake_y);
        uint8_t hflip = (e->dir < 0) ? 1u : 0u;
        uint8_t pal = (e->hurt_timer > 0) ? 0u : ((e->type == EN_ELDERBUG) ? 0u : 2u);
        uint8_t anim = (uint8_t)((frame_cnt >> 3) & 1u);

        if (e->type == EN_BOSS_FK) {
            uint16_t tl = SPR_FK_IDLE_L, tr = SPR_FK_IDLE_R;
            if (e->state == 3) { tl = SPR_FK_STAG_L; tr = SPR_FK_STAG_R; }
            else if (e->state == 1 && e->timer >= 18) { tl = SPR_FK_SLAM_L; tr = SPR_FK_SLAM_R; }
            if (hflip) {
                hal_spr_add(sx,        sy, SPR_SIZE_3X4, TILE_ATTR(pal, 1, 0, 1, tr));
                hal_spr_add(sx + 24,   sy, SPR_SIZE_3X4, TILE_ATTR(pal, 1, 0, 1, tl));
            } else {
                hal_spr_add(sx,        sy, SPR_SIZE_3X4, TILE_ATTR(pal, 1, 0, 0, tl));
                hal_spr_add(sx + 24,   sy, SPR_SIZE_3X4, TILE_ATTR(pal, 1, 0, 0, tr));
            }
        } else if (e->type == EN_HUSKGUARD) {
            uint16_t ht = (e->state == 1 && e->timer >= 18) ? SPR_HUSK_SLAM : SPR_HUSK1;
            hal_spr_add(sx, sy, SPR_SIZE_3X3, TILE_ATTR(pal, 1, 0, hflip, ht));
        } else if (e->type == EN_ELDERBUG) {
            hal_spr_add(sx, sy, SPR_SIZE_2X3, TILE_ATTR(0, 0, 0, 0, SPR_ELDERBUG));
        } else if (e->type == EN_GRUB) {
            hal_spr_add(sx, sy, SPR_SIZE_2X2, TILE_ATTR(2, 0, 0, 0, anim ? SPR_GRUB1 : SPR_GRUB2));
        } else if (e->type == EN_CRAWLID) {
            hal_spr_add(sx, sy, SPR_SIZE_2X2, TILE_ATTR(pal, 0, 0, hflip, anim ? SPR_CRAWLID1 : SPR_CRAWLID2));
        } else if (e->type == EN_VENGEFLY) {
            hal_spr_add(sx, sy, SPR_SIZE_2X2, TILE_ATTR(pal, 0, 0, hflip, anim ? SPR_VENGEFLY1 : SPR_VENGEFLY2));
        } else if (e->type == EN_GRUZZER) {
            hal_spr_add(sx, sy, SPR_SIZE_2X2, TILE_ATTR(pal, 0, 0, hflip, anim ? SPR_GRUZZER1 : SPR_GRUZZER2));
        }
    }

    /* Draw Projectiles */
    for (uint8_t i = 0; i < MAX_ACTIVE_PROJ; i++) {
        Projectile *pr = &projs[i];
        if (!pr->active) continue;
        int16_t rx = (int16_t)((pr->x8 >> FP_SHIFT) - scroll_x);
        int16_t ry = (int16_t)((pr->y8 >> FP_SHIFT) + 24 + shake_y);
        if (pr->kind == 0) {
            uint16_t ft = ((frame_cnt >> 2) & 1u) ? SPR_SPIRIT1 : SPR_SPIRIT2;
            hal_spr_add(rx, ry, SPR_SIZE_3X2, TILE_ATTR(0, 1, 0, (pr->vx8 < 0) ? 1u : 0u, ft));
        } else if (pr->kind == 1) {
            hal_spr_add(rx, ry, SPR_SIZE_2X2, TILE_ATTR(2, 1, 0, 0, SPR_WAVE));
        } else {
            hal_spr_add(rx, ry, SPR_SIZE_2X2, TILE_ATTR(1, 1, 0, 0, SPR_ROCK));
        }
    }

    /* Draw Geo Coins */
    for (uint8_t i = 0; i < MAX_ACTIVE_GEOS; i++) {
        if (!geos[i].active) continue;
        int16_t gx = (int16_t)((geos[i].x8 >> FP_SHIFT) - scroll_x);
        int16_t gy = (int16_t)((geos[i].y8 >> FP_SHIFT) + 24 + shake_y);
        hal_spr_add(gx, gy, SPR_SIZE_1X1, TILE_ATTR(0, 0, 0, 0, ((frame_cnt >> 2) & 1u) ? SPR_GEO1 : SPR_GEO2));
    }

    /* Draw Sparks */
    for (uint8_t i = 0; i < MAX_ACTIVE_FX; i++) {
        if (!sparks[i].active) continue;
        hal_spr_add((int16_t)(sparks[i].x - scroll_x - 8), (int16_t)(sparks[i].y + 16), SPR_SIZE_2X2, TILE_ATTR(0, 1, 0, 0, SPR_SPARK));
    }
}

#ifdef HOST_TEST
void game_get_snapshot(GameSnapshot *out) {
    out->state = game_state;
    out->room_id = cur_room;
    out->px = (int16_t)(px8 >> FP_SHIFT);
    out->py = (int16_t)(py8 >> FP_SHIFT);
    out->hp = p_hp;
    out->max_hp = p_max_hp;
    out->soul = p_soul;
    out->geo = p_geo;
    out->has_spirit = has_spirit;
    out->has_dash = has_dash;
    out->has_claw = has_claw;
    out->boss_defeated = boss_defeated;
    out->grubs_mask = grubs_mask;
    out->frames = frame_cnt;
}

void game_debug_grant(uint8_t spirit, uint8_t dash, uint8_t claw) {
    has_spirit = spirit;
    has_dash = dash;
    has_claw = claw;
}

void game_debug_warp(uint8_t room_id, int16_t px, int16_t py) {
    load_room(room_id, px, py);
}
#endif
