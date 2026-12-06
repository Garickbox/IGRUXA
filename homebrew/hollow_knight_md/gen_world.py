#!/usr/bin/env python3
"""
Generates world_data.h for HOLLOW KNIGHT: CROSSROADS (16-Bit Sega Mega Drive):
8 interconnected 80x25 rooms, doors, enemies, benches, relics, breakables, grubs,
and verifies every door/spawn/relic lands cleanly on open space without solid collisions.
"""

import os

ROOM_W = 80
ROOM_H = 25
MAX_ROOMS = 8
MAX_DOORS = 4
MAX_ENEMIES = 8
MAX_PICKUPS = 6

# Tile semantic codes (mapped to art_data.h tile IDs & flags in world.c)
T_EMPTY      = 0
T_STONE      = 1   # solid stone fill
T_STONE_TOP  = 2   # solid stone top cap
T_MOSS_TOP   = 3   # solid moss top cap
T_PLAT       = 4   # one-way thin stone platform
T_MOSS_PLAT  = 5   # one-way moss platform
T_CRACK      = 6   # breakable wall (3 hits or fireball)
T_SPIKE_U    = 7   # floor spike (pogo-able!)
T_SPIKE_D    = 8   # ceiling spike
T_ACID_TOP   = 9   # bubbling acid hazard
T_ACID_FILL  = 10  # acid body hazard
T_BENCH_L    = 11  # non-solid bench left
T_BENCH_R    = 12  # non-solid bench right
T_LAMP_TOP   = 13  # Dirtmouth lantern top
T_LAMP_POST  = 14  # lantern post
T_DOOR_L     = 15  # doorway frame left
T_DOOR_R     = 16  # doorway frame right
T_DOOR_VOID  = 17  # doorway dark interior
T_GATE       = 18  # solid gate bar
T_PEDESTAL   = 19  # relic pedestal
T_SIGN       = 20  # Elderbug / lore signpost
T_TOTEM      = 21  # Soul Totem (hit for +22 Soul!)

CHAR_TO_TILE = {
    '.': T_EMPTY,
    '#': T_STONE,
    '=': T_STONE_TOP,
    'm': T_MOSS_TOP,
    '-': T_PLAT,
    '~': T_MOSS_PLAT,
    'B': T_CRACK,
    '^': T_SPIKE_U,
    'v': T_SPIKE_D,
    'a': T_ACID_TOP,
    'A': T_ACID_FILL,
    '[': T_BENCH_L,
    ']': T_BENCH_R,
    'L': T_LAMP_TOP,
    'l': T_LAMP_POST,
    '(': T_DOOR_L,
    ')': T_DOOR_R,
    'D': T_DOOR_VOID,
    'G': T_GATE,
    'P': T_PEDESTAL,
    'S': T_SIGN,
    'T': T_TOTEM,
}

SOLID_CODES = {T_STONE, T_STONE_TOP, T_MOSS_TOP, T_CRACK, T_GATE}

# Enemy types
EN_NONE      = 0
EN_CRAWLID   = 1
EN_VENGEFLY  = 2
EN_GRUZZER   = 3
EN_HUSKGUARD = 4
EN_GRUB      = 5
EN_ELDERBUG  = 6
EN_BOSS_FK   = 7

# Pickup / Relic types
PK_NONE      = 0
PK_SPIRIT    = 1
PK_DASH      = 2
PK_CLAW      = 3
PK_MASKSHARD = 4
PK_GEO_CACHE = 5

def make_grid(lines):
    assert len(lines) == ROOM_H, f"Expected {ROOM_H} rows, got {len(lines)}"
    out = []
    for r_idx, ln in enumerate(lines):
        assert len(ln) == ROOM_W, f"Row {r_idx}: expected {ROOM_W} cols, got {len(ln)}: {ln}"
        out.append([CHAR_TO_TILE[c] for c in ln])
    return out

def blank_room(theme="stone"):
    top = '=' if theme == "stone" else 'm'
    g = [list('.' * ROOM_W) for _ in range(ROOM_H)]
    for x in range(ROOM_W):
        g[0][x] = '#'
        g[1][x] = '#'
        g[22][x] = top
        g[23][x] = '#'
        g[24][x] = '#'
    for y in range(ROOM_H):
        g[y][0] = '#'
        g[y][1] = '#'
        g[y][ROOM_W - 2] = '#'
        g[y][ROOM_W - 1] = '#'
    return g

def paint_rect(g, x0, y0, w, h, ch):
    for y in range(y0, y0 + h):
        for x in range(x0, x0 + w):
            if 0 <= x < ROOM_W and 0 <= y < ROOM_H:
                g[y][x] = ch

def paint_row(g, x0, y, w, ch):
    paint_rect(g, x0, y, w, 1, ch)

def put(g, x, y, ch):
    g[y][x] = ch

def make_door(g, x_left, y_bot, open_wall=True):
    """Places a 4-wide x 4-tall arched doorway whose floor is y_bot+1."""
    for dy in range(4):
        y = y_bot - dy
        g[y][x_left] = 'D'
        g[y][x_left + 1] = 'D'
        g[y][x_left + 2] = 'D'
        g[y][x_left + 3] = 'D'
    if open_wall and x_left <= 3:
        paint_rect(g, 0, y_bot - 3, 2, 4, 'D')
    if open_wall and x_left >= ROOM_W - 6:
        paint_rect(g, ROOM_W - 2, y_bot - 3, 2, 4, 'D')

def finalize(g):
    return make_grid(["".join(r) for r in g])

def build_rooms():
    rooms = []

    # ------------------------------------------------------------------
    # ROOM 0: DIRTMOUTH OUTPOST
    # ------------------------------------------------------------------
    r0 = blank_room("stone")
    # Decorative raised ruin left & well opening on right (col 58..63)
    paint_rect(r0, 2, 16, 8, 6, '#')
    paint_row(r0, 2, 16, 8, '=')
    paint_row(r0, 10, 19, 3, '-')
    put(r0, 14, 19, 'L'); put(r0, 14, 20, 'l'); put(r0, 14, 21, 'l')
    put(r0, 22, 21, 'S')
    put(r0, 29, 21, '['); put(r0, 30, 21, ']')
    put(r0, 36, 19, 'L'); put(r0, 36, 20, 'l'); put(r0, 36, 21, 'l')
    # Well masonry curb and open shaft down to Crossroads
    paint_rect(r0, 52, 19, 4, 3, '#'); paint_row(r0, 52, 19, 4, '=')
    paint_rect(r0, 62, 19, 4, 3, '#'); paint_row(r0, 62, 19, 4, '=')
    paint_rect(r0, 56, 22, 6, 3, 'D')  # open well drop!
    put(r0, 68, 19, 'L'); put(r0, 68, 20, 'l'); put(r0, 68, 21, 'l')
    put(r0, 72, 21, 'T')  # Soul Totem
    rooms.append({
        "name": "DIRTMOUTH",
        "theme": 0,
        "grid": finalize(r0),
        "bench": (29 * 8, 21 * 8),
        "doors": [
            # Well drop -> Room 1 top shaft
            {"x": 56 * 8, "y": 23 * 8, "w": 6 * 8, "h": 16, "to": 1, "sx": 10 * 8, "sy": 4 * 8},
        ],
        "enemies": [
            (EN_ELDERBUG, 18 * 8, 19 * 8, 0),
        ],
        "pickups": [
            (PK_GEO_CACHE, 6 * 8, 14 * 8, 15),
        ],
    })

    # ------------------------------------------------------------------
    # ROOM 1: CROSSROADS ENTRY SHAFT
    # ------------------------------------------------------------------
    r1 = blank_room("stone")
    # Open shaft top at col 8..13 matching Dirtmouth well
    paint_rect(r1, 8, 0, 6, 2, 'D')
    # Stepped platforms inside the shaft so you can climb back up to Dirtmouth!
    paint_row(r1, 5, 4, 4, '-')
    paint_row(r1, 14, 7, 5, '-')
    paint_row(r1, 5, 11, 5, '-')
    paint_row(r1, 14, 15, 6, '-')
    paint_row(r1, 6, 18, 5, '-')
    # Mid chamber platforms & stone pillar
    paint_rect(r1, 26, 17, 10, 5, '#'); paint_row(r1, 26, 17, 10, '=')
    paint_row(r1, 38, 13, 8, '-')
    paint_rect(r1, 48, 15, 8, 7, '#'); paint_row(r1, 48, 15, 8, '=')
    put(r1, 40, 21, 'S')
    put(r1, 62, 19, 'L'); put(r1, 62, 20, 'l'); put(r1, 62, 21, 'l')
    # Small spike pit + bridge
    paint_row(r1, 58, 21, 3, '^')
    paint_row(r1, 57, 17, 5, '-')
    # Left door -> Room 2 (Ancestral Mound), Right door -> Room 3 (Crossroads Hub)
    make_door(r1, 2, 21)
    make_door(r1, 74, 21)
    rooms.append({
        "name": "CROSSROADS",
        "theme": 0,
        "grid": finalize(r1),
        "bench": (0, 0),
        "doors": [
            {"x": 8 * 8,  "y": 0,      "w": 6 * 8, "h": 18, "to": 0, "sx": 58 * 8, "sy": 17 * 8},
            {"x": 0,      "y": 18 * 8, "w": 24,    "h": 32, "to": 2, "sx": 72 * 8, "sy": 19 * 8},
            {"x": 76 * 8, "y": 18 * 8, "w": 32,    "h": 32, "to": 3, "sx": 5 * 8,  "sy": 19 * 8},
        ],
        "enemies": [
            (EN_CRAWLID,  28 * 8, 15 * 8, 0),
            (EN_CRAWLID,  65 * 8, 20 * 8, 0),
            (EN_VENGEFLY, 42 * 8, 10 * 8, 0),
        ],
        "pickups": [
            (PK_GEO_CACHE, 51 * 8, 13 * 8, 20),
        ],
    })

    # ------------------------------------------------------------------
    # ROOM 2: ANCESTRAL MOUND (VENGEFUL SPIRIT SHRINE + GRUB #1)
    # ------------------------------------------------------------------
    r2 = blank_room("stone")
    make_door(r2, 74, 21)
    # Pogo / platforming spike valley
    paint_row(r2, 50, 21, 10, '^')
    paint_row(r2, 52, 18, 5, '-')
    paint_rect(r2, 38, 18, 12, 4, '#'); paint_row(r2, 38, 18, 12, '=')
    paint_row(r2, 24, 21, 14, '^')
    paint_row(r2, 26, 17, 4, '-')
    paint_row(r2, 32, 14, 5, '-')
    # Secret high shelf left for Grub #1
    paint_row(r2, 14, 12, 9, '-')
    paint_rect(r2, 4, 9, 10, 2, '#'); paint_row(r2, 4, 9, 10, '=')
    # Left shrine pedestal with Vengeful Spirit
    paint_rect(r2, 4, 19, 14, 3, '#'); paint_row(r2, 4, 19, 14, '=')
    put(r2, 10, 18, 'P')
    put(r2, 19, 21, 'T')
    rooms.append({
        "name": "ANCESTRAL MOUND",
        "theme": 0,
        "grid": finalize(r2),
        "bench": (0, 0),
        "doors": [
            {"x": 76 * 8, "y": 18 * 8, "w": 32, "h": 32, "to": 1, "sx": 5 * 8, "sy": 19 * 8},
        ],
        "enemies": [
            (EN_CRAWLID,  41 * 8, 16 * 8, 0),
            (EN_VENGEFLY, 30 * 8, 10 * 8, 0),
            (EN_VENGEFLY, 56 * 8, 12 * 8, 0),
            (EN_GRUB,      8 * 8,  7 * 8, 0),  # Grub ID 0
        ],
        "pickups": [
            (PK_SPIRIT, 10 * 8, 16 * 8, 0),
        ],
    })

    # ------------------------------------------------------------------
    # ROOM 3: CROSSROADS HEART (CENTRAL BENCH, 3 ROUTES)
    # ------------------------------------------------------------------
    r3 = blank_room("stone")
    make_door(r3, 2, 21)   # Left -> Room 1
    # Upper-right door -> Room 4 (Pilgrims Way)
    paint_rect(r3, 62, 12, 16, 2, '#'); paint_row(r3, 62, 12, 16, '=')
    make_door(r3, 74, 11)
    # Lower-right door -> Room 7 (False Knight Sanctum)
    make_door(r3, 74, 21)
    # Central gothic bench shrine
    paint_rect(r3, 30, 18, 16, 4, '#'); paint_row(r3, 30, 18, 16, '=')
    put(r3, 37, 17, '['); put(r3, 38, 17, ']')
    put(r3, 34, 15, 'L'); put(r3, 34, 16, 'l'); put(r3, 34, 17, 'l')
    put(r3, 42, 15, 'L'); put(r3, 42, 16, 'l'); put(r3, 42, 17, 'l')
    # Ascent platforms to upper-right ledge & Mantis Spire return ledge
    paint_row(r3, 20, 15, 7, '-')
    paint_row(r3, 49, 15, 7, '-')
    paint_row(r3, 56, 12, 6, '-')
    # Lower-right spike moat protecting Boss Sanctum (dash or pogo across!)
    paint_row(r3, 54, 21, 9, '^')
    paint_row(r3, 64, 20, 3, '=')
    paint_row(r3, 64, 21, 3, '#')
    # Breakable barrier in front of Boss gate (can smash with Nail/Fireball!)
    paint_rect(r3, 70, 18, 2, 4, 'B')
    put(r3, 12, 21, 'T')
    rooms.append({
        "name": "CROSSROADS HUB",
        "theme": 0,
        "grid": finalize(r3),
        "bench": (37 * 8, 17 * 8),
        "doors": [
            {"x": 0,      "y": 18 * 8, "w": 24, "h": 32, "to": 1, "sx": 71 * 8, "sy": 19 * 8},
            {"x": 76 * 8, "y":  8 * 8, "w": 32, "h": 32, "to": 4, "sx":  5 * 8, "sy": 19 * 8},
            {"x": 76 * 8, "y": 18 * 8, "w": 32, "h": 32, "to": 7, "sx":  5 * 8, "sy": 19 * 8},
        ],
        "enemies": [
            (EN_CRAWLID, 18 * 8, 20 * 8, 0),
            (EN_GRUZZER, 25 * 8, 10 * 8, 0),
            (EN_GRUZZER, 53 * 8,  9 * 8, 0),
        ],
        "pickups": [
            (PK_GEO_CACHE, 45 * 8, 16 * 8, 25),
        ],
    })

    # ------------------------------------------------------------------
    # ROOM 4: PILGRIM'S WAY (HUSK GUARD + SECRET MASK SHARD!)
    # ------------------------------------------------------------------
    r4 = blank_room("stone")
    make_door(r4, 2, 21)
    make_door(r4, 74, 21)
    # Stepped arena with Husk Guard patrolling center
    paint_rect(r4, 16, 18, 7, 4, '#'); paint_row(r4, 16, 18, 7, '=')
    paint_row(r4, 26, 15, 10, '-')
    # Secret upper-right chamber behind breakable wall!
    paint_rect(r4, 48, 13, 24, 2, '#'); paint_row(r4, 48, 13, 24, '=')
    paint_rect(r4, 52, 9, 2, 4, 'B')   # Breakable wall guarding Mask Shard!
    paint_row(r4, 42, 16, 6, '-')
    put(r4, 65, 12, 'P')               # Mask Shard pedestal!
    put(r4, 68, 12, 'T')               # Soul Totem
    # Lower spike hazard under secret room
    paint_row(r4, 52, 21, 8, '^')
    paint_row(r4, 54, 18, 4, '-')
    rooms.append({
        "name": "PILGRIMS WAY",
        "theme": 0,
        "grid": finalize(r4),
        "bench": (0, 0),
        "doors": [
            {"x": 0,      "y": 18 * 8, "w": 24, "h": 32, "to": 3, "sx": 70 * 8, "sy":  9 * 8},
            {"x": 76 * 8, "y": 18 * 8, "w": 32, "h": 32, "to": 5, "sx":  5 * 8, "sy": 19 * 8},
        ],
        "enemies": [
            (EN_HUSKGUARD, 34 * 8, 19 * 8, 0),
            (EN_VENGEFLY,  22 * 8, 11 * 8, 0),
            (EN_CRAWLID,   64 * 8, 20 * 8, 0),
        ],
        "pickups": [
            (PK_MASKSHARD, 65 * 8, 10 * 8, 0),
        ],
    })

    # ------------------------------------------------------------------
    # ROOM 5: GREENPATH OVERGROWTH (ACID + MOTHWING CLOAK + GRUB #2)
    # ------------------------------------------------------------------
    r5 = blank_room("moss")
    make_door(r5, 2, 21)
    # Upper-right exit -> Room 6 (Mantis Spire)
    paint_rect(r5, 62, 13, 16, 2, '#'); paint_row(r5, 62, 13, 16, 'm')
    make_door(r5, 74, 12)
    # Bubbling Acid Lakes across floor
    paint_rect(r5, 14, 22, 16, 1, 'a'); paint_rect(r5, 14, 23, 16, 2, 'A')
    paint_rect(r5, 36, 22, 18, 1, 'a'); paint_rect(r5, 36, 23, 18, 2, 'A')
    # Stepping moss islands & platforms over acid
    paint_rect(r5, 18, 18, 5, 4, '#'); paint_row(r5, 18, 18, 5, 'm')
    paint_row(r5, 26, 15, 5, '~')
    paint_rect(r5, 30, 17, 6, 5, '#'); paint_row(r5, 30, 17, 6, 'm')
    paint_row(r5, 39, 14, 5, '~')
    paint_row(r5, 47, 16, 5, '~')
    # Secret high branch with Grub #2
    paint_row(r5, 31, 12, 4, '~')
    paint_row(r5, 35, 9, 10, '~')
    # Right shrine for Mothwing Cloak (Air Dash!)
    paint_rect(r5, 56, 19, 16, 3, '#'); paint_row(r5, 56, 19, 16, 'm')
    put(r5, 66, 18, 'P')
    put(r5, 59, 18, 'T')
    # Platform to reach upper-right exit once Dash is unlocked!
    paint_row(r5, 54, 15, 5, '~')
    rooms.append({
        "name": "GREENPATH",
        "theme": 1,
        "grid": finalize(r5),
        "bench": (0, 0),
        "doors": [
            {"x": 0,      "y": 18 * 8, "w": 24, "h": 32, "to": 4, "sx": 71 * 8, "sy": 19 * 8},
            {"x": 76 * 8, "y":  9 * 8, "w": 32, "h": 32, "to": 6, "sx":  5 * 8, "sy": 19 * 8},
        ],
        "enemies": [
            (EN_GRUZZER,  23 * 8, 13 * 8, 0),
            (EN_VENGEFLY, 44 * 8, 11 * 8, 0),
            (EN_GRUZZER,  50 * 8, 12 * 8, 0),
            (EN_GRUB,     39 * 8,  7 * 8, 1),  # Grub ID 1
        ],
        "pickups": [
            (PK_DASH, 66 * 8, 16 * 8, 0),
        ],
    })

    # ------------------------------------------------------------------
    # ROOM 6: MANTIS SPIRE (MANTIS CLAW WALL-JUMP + GRUB #3 + SHORTCUT!)
    # ------------------------------------------------------------------
    r6 = blank_room("moss")
    make_door(r6, 2, 21)
    # Shortcut door top-right back to Crossroads Hub upper ledge!
    paint_rect(r6, 66, 10, 12, 2, '#'); paint_row(r6, 66, 10, 12, '=')
    make_door(r6, 74, 9)
    # Gap requiring Dash across spikes to Mantis Claw pedestal
    paint_row(r6, 14, 21, 12, '^')
    paint_row(r6, 18, 17, 4, '-')
    paint_rect(r6, 28, 19, 12, 3, '#'); paint_row(r6, 28, 19, 12, '=')
    put(r6, 34, 18, 'P')  # Mantis Claw Pedestal!
    # Vertical Wall-Jump Chimney (cols 48..58)! Left wall at 46..47, Right wall at 59..60
    paint_rect(r6, 46, 7, 2, 12, '#')
    paint_rect(r6, 59, 10, 2, 12, '#'); paint_row(r6, 59, 10, 2, '=')
    # Extra rescue step on chimney bottom-right just in case + platform to Grub #3
    paint_row(r6, 40, 16, 5, '-')
    paint_row(r6, 50, 15, 4, '-')
    paint_row(r6, 61, 13, 5, '-')
    # Grub #3 perched on top-left wall-jump ledge
    paint_rect(r6, 18, 8, 12, 2, '#'); paint_row(r6, 18, 8, 12, '=')
    paint_row(r6, 32, 9, 6, '-')
    paint_row(r6, 39, 7, 7, '-')
    rooms.append({
        "name": "MANTIS SPIRE",
        "theme": 0,
        "grid": finalize(r6),
        "bench": (0, 0),
        "doors": [
            {"x": 0,      "y": 18 * 8, "w": 24, "h": 32, "to": 5, "sx": 70 * 8, "sy": 10 * 8},
            {"x": 76 * 8, "y":  6 * 8, "w": 32, "h": 32, "to": 3, "sx": 66 * 8, "sy":  9 * 8},
        ],
        "enemies": [
            (EN_VENGEFLY,  22 * 8, 13 * 8, 0),
            (EN_HUSKGUARD, 65 * 8, 19 * 8, 0),
            (EN_GRUB,      23 * 8,  6 * 8, 2),  # Grub ID 2
        ],
        "pickups": [
            (PK_CLAW,      34 * 8, 16 * 8, 0),
            (PK_GEO_CACHE, 71 * 8, 20 * 8, 40),
        ],
    })

    # ------------------------------------------------------------------
    # ROOM 7: FALSE KNIGHT BOSS SANCTUM
    # ------------------------------------------------------------------
    r7 = blank_room("stone")
    make_door(r7, 2, 21)
    # High dodge platforms on left & right of Boss Arena
    paint_row(r7, 14, 15, 8, '-')
    paint_row(r7, 56, 15, 8, '-')
    put(r7, 8, 21, 'T')  # Soul Totem before battle!
    put(r7, 12, 19, 'L'); put(r7, 12, 20, 'l'); put(r7, 12, 21, 'l')
    put(r7, 66, 19, 'L'); put(r7, 66, 20, 'l'); put(r7, 66, 21, 'l')
    rooms.append({
        "name": "BOSS SANCTUM",
        "theme": 0,
        "grid": finalize(r7),
        "bench": (0, 0),
        "doors": [
            {"x": 0, "y": 18 * 8, "w": 24, "h": 32, "to": 3, "sx": 68 * 8, "sy": 19 * 8},
        ],
        "enemies": [
            (EN_BOSS_FK, 58 * 8, 17 * 8, 0),
        ],
        "pickups": [],
    })

    return rooms

def validate_rooms(rooms):
    for idx, rm in enumerate(rooms):
        g = rm["grid"]
        for d in rm["doors"]:
            tgt = rooms[d["to"]]
            tg = tgt["grid"]
            tx = d["sx"] // 8
            ty = d["sy"] // 8
            # Verify 2x3 tiles at spawn are non-solid and non-hazard
            for dy in range(3):
                for dx in range(2):
                    assert 0 <= tx + dx < ROOM_W and 0 <= ty + dy < ROOM_H, \
                        f"Room {idx} -> {d['to']} spawn out of bounds ({tx+dx},{ty+dy})"
                    code = tg[ty + dy][tx + dx]
                    assert code not in SOLID_CODES and code not in (T_SPIKE_U, T_SPIKE_D, T_ACID_TOP, T_ACID_FILL), \
                        f"Room {idx} -> {d['to']} spawn collides with tile {code} at ({tx+dx},{ty+dy})"
        for etype, ex, ey, _ in rm["enemies"]:
            tx, ty = ex // 8, ey // 8
            assert 0 <= tx < ROOM_W and 0 <= ty < ROOM_H, f"Enemy OOB in room {idx}"
        for ptype, px, py, _ in rm["pickups"]:
            tx, ty = px // 8, py // 8
            assert 0 <= tx < ROOM_W and 0 <= ty < ROOM_H, f"Pickup OOB in room {idx}"
            assert g[ty][tx] not in SOLID_CODES, f"Pickup inside solid in room {idx}"
    print(f"Validated all {len(rooms)} rooms, doors, spawns, enemies, and pickups!")

def main():
    rooms = build_rooms()
    validate_rooms(rooms)
    out_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "world_data.h")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("/* Auto-generated by gen_world.py — DO NOT EDIT */\n")
        f.write("#ifndef WORLD_DATA_H\n#define WORLD_DATA_H\n\n#include <stdint.h>\n\n")
        f.write(f"#define ROOM_W {ROOM_W}\n#define ROOM_H {ROOM_H}\n")
        f.write(f"#define NUM_ROOMS {len(rooms)}\n")
        f.write(f"#define MAX_DOORS {MAX_DOORS}\n#define MAX_ENEMIES {MAX_ENEMIES}\n#define MAX_PICKUPS {MAX_PICKUPS}\n\n")

        defs = [
            ("T_EMPTY", T_EMPTY), ("T_STONE", T_STONE), ("T_STONE_TOP", T_STONE_TOP),
            ("T_MOSS_TOP", T_MOSS_TOP), ("T_PLAT", T_PLAT), ("T_MOSS_PLAT", T_MOSS_PLAT),
            ("T_CRACK", T_CRACK), ("T_SPIKE_U", T_SPIKE_U), ("T_SPIKE_D", T_SPIKE_D),
            ("T_ACID_TOP", T_ACID_TOP), ("T_ACID_FILL", T_ACID_FILL),
            ("T_BENCH_L", T_BENCH_L), ("T_BENCH_R", T_BENCH_R),
            ("T_LAMP_TOP", T_LAMP_TOP), ("T_LAMP_POST", T_LAMP_POST),
            ("T_DOOR_L", T_DOOR_L), ("T_DOOR_R", T_DOOR_R), ("T_DOOR_VOID", T_DOOR_VOID),
            ("T_GATE", T_GATE), ("T_PEDESTAL", T_PEDESTAL), ("T_SIGN", T_SIGN), ("T_TOTEM", T_TOTEM),
            ("EN_NONE", EN_NONE), ("EN_CRAWLID", EN_CRAWLID), ("EN_VENGEFLY", EN_VENGEFLY),
            ("EN_GRUZZER", EN_GRUZZER), ("EN_HUSKGUARD", EN_HUSKGUARD),
            ("EN_GRUB", EN_GRUB), ("EN_ELDERBUG", EN_ELDERBUG), ("EN_BOSS_FK", EN_BOSS_FK),
            ("PK_NONE", PK_NONE), ("PK_SPIRIT", PK_SPIRIT), ("PK_DASH", PK_DASH),
            ("PK_CLAW", PK_CLAW), ("PK_MASKSHARD", PK_MASKSHARD), ("PK_GEO_CACHE", PK_GEO_CACHE),
        ]
        for k, v in defs:
            f.write(f"#define {k} {v}\n")

        f.write("""
typedef struct {
    int16_t x, y, w, h;
    uint8_t to_room;
    int16_t spawn_x, spawn_y;
} DoorDef;

typedef struct {
    uint8_t type;
    int16_t x, y;
    uint8_t param;
} EnemySpawnDef;

typedef struct {
    uint8_t type;
    int16_t x, y;
    uint8_t param;
} PickupDef;

typedef struct {
    const char *name;
    uint8_t theme;
    int16_t bench_x, bench_y;
    uint8_t num_doors;
    DoorDef doors[MAX_DOORS];
    uint8_t num_enemies;
    EnemySpawnDef enemies[MAX_ENEMIES];
    uint8_t num_pickups;
    PickupDef pickups[MAX_PICKUPS];
    uint8_t tiles[ROOM_H][ROOM_W];
} RoomDef;

""")
        f.write(f"static const RoomDef world_rooms[NUM_ROOMS] = {{\n")
        for rm in rooms:
            f.write("  {\n")
            f.write(f'    "{rm["name"]}", {rm["theme"]}, {rm["bench"][0]}, {rm["bench"][1]},\n')
            doors = rm["doors"] + [{"x":0,"y":0,"w":0,"h":0,"to":0,"sx":0,"sy":0}] * (MAX_DOORS - len(rm["doors"]))
            f.write(f"    {len(rm['doors'])}, {{\n")
            for d in doors:
                f.write(f"      {{{d['x']}, {d['y']}, {d['w']}, {d['h']}, {d['to']}, {d['sx']}, {d['sy']}}},\n")
            f.write("    },\n")
            enemies = rm["enemies"] + [(0,0,0,0)] * (MAX_ENEMIES - len(rm["enemies"]))
            f.write(f"    {len(rm['enemies'])}, {{\n")
            for e in enemies:
                f.write(f"      {{{e[0]}, {e[1]}, {e[2]}, {e[3]}}},\n")
            f.write("    },\n")
            pickups = rm["pickups"] + [(0,0,0,0)] * (MAX_PICKUPS - len(rm["pickups"]))
            f.write(f"    {len(rm['pickups'])}, {{\n")
            for p in pickups:
                f.write(f"      {{{p[0]}, {p[1]}, {p[2]}, {p[3]}}},\n")
            f.write("    },\n")
            f.write("    {\n")
            for row in rm["grid"]:
                f.write("      {" + ",".join(str(x) for x in row) + "},\n")
            f.write("    }\n")
            f.write("  },\n")
        f.write("};\n\n#endif /* WORLD_DATA_H */\n")

    print(f"Generated {out_path}")

if __name__ == "__main__":
    main()
