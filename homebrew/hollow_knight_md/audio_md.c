#ifndef HOST_TEST
#include "hal_md.h"

#define YM_ADDR0 ((volatile uint8_t *)0x00A04000)
#define YM_DATA0 ((volatile uint8_t *)0x00A04001)
#define YM_ADDR1 ((volatile uint8_t *)0x00A04002)
#define YM_DATA1 ((volatile uint8_t *)0x00A04003)
#define PSG_PORT ((volatile uint8_t *)0x00C00011)

static void ym_wait(void) {
    for (uint16_t i = 0; i < 64; i++) {
        if (!(*YM_ADDR0 & 0x80u)) break;
    }
}

static void ym_w0(uint8_t reg, uint8_t val) {
    ym_wait();
    *YM_ADDR0 = reg;
    ym_wait();
    *YM_DATA0 = val;
}

static void ym_w1(uint8_t reg, uint8_t val) {
    ym_wait();
    *YM_ADDR1 = reg;
    ym_wait();
    *YM_DATA1 = val;
}

static void psg_write(uint8_t b) {
    *PSG_PORT = b;
}

static void psg_tone(uint8_t ch, uint16_t period, uint8_t atten) {
    if (period > 1023u) period = 1023u;
    if (atten > 15u) atten = 15u;
    psg_write((uint8_t)(0x80u | ((ch & 3u) << 5) | (period & 0x0Fu)));
    psg_write((uint8_t)((period >> 4) & 0x3Fu));
    psg_write((uint8_t)(0x90u | ((ch & 3u) << 5) | atten));
}

static void psg_noise(uint8_t mode, uint8_t atten) {
    psg_write((uint8_t)(0xE0u | (mode & 7u)));
    psg_write((uint8_t)(0xF0u | (atten & 0x0Fu)));
}

/* Precomputed NTSC YM2612 F-Numbers (block 4 base, octaves shifted via block 2..5) */
/* C, C#, D, D#, E, F, F#, G, G#, A, A#, B */
static const uint16_t fm_fnum[12] = {
    644, 682, 723, 766, 811, 859, 910, 965, 1022, 1083, 1147, 1215
};

/* Load atmospheric 4-op FM instruments into Ch 0 (Bell/Piano), Ch 1 (Sub Bass), Ch 2 (Pad/Brass) */
static void fm_load_patch_bell(uint8_t ch) {
    static const uint8_t op_off[4] = {0, 8, 4, 12};
    static const uint8_t mul[4] = {1, 2, 1, 1};
    static const uint8_t tl[4]  = {34, 42, 46, 12};
    static const uint8_t ar[4]  = {31, 31, 28, 31};
    static const uint8_t dr[4]  = {12, 14, 10, 9};
    static const uint8_t sr[4]  = {5, 6, 4, 5};
    static const uint8_t rr[4]  = {6, 7, 6, 6};
    static const uint8_t sl[4]  = {3, 4, 4, 2};
    ym_w0((uint8_t)(0xB0u + ch), 0x24u); /* Alg 4 + FB 4 */
    ym_w0((uint8_t)(0xB4u + ch), 0xC0u); /* Stereo L+R */
    for (uint8_t i = 0; i < 4; i++) {
        uint8_t r = (uint8_t)(ch + op_off[i]);
        ym_w0((uint8_t)(0x30u + r), mul[i]);
        ym_w0((uint8_t)(0x40u + r), tl[i]);
        ym_w0((uint8_t)(0x50u + r), (uint8_t)(0x40u | ar[i]));
        ym_w0((uint8_t)(0x60u + r), dr[i]);
        ym_w0((uint8_t)(0x70u + r), sr[i]);
        ym_w0((uint8_t)(0x80u + r), (uint8_t)((sl[i] << 4) | rr[i]));
    }
}

static void fm_load_patch_bass(uint8_t ch) {
    static const uint8_t op_off[4] = {0, 8, 4, 12};
    static const uint8_t mul[4] = {1, 2, 1, 1};
    static const uint8_t tl[4]  = {26, 36, 32, 14};
    static const uint8_t ar[4]  = {28, 28, 26, 28};
    static const uint8_t dr[4]  = {8, 10, 7, 6};
    static const uint8_t sr[4]  = {2, 3, 2, 2};
    static const uint8_t rr[4]  = {5, 5, 5, 5};
    ym_w0((uint8_t)(0xB0u + ch), 0x32u); /* Alg 2 + FB 6 */
    ym_w0((uint8_t)(0xB4u + ch), 0xC0u);
    for (uint8_t i = 0; i < 4; i++) {
        uint8_t r = (uint8_t)(ch + op_off[i]);
        ym_w0((uint8_t)(0x30u + r), mul[i]);
        ym_w0((uint8_t)(0x40u + r), tl[i]);
        ym_w0((uint8_t)(0x50u + r), (uint8_t)(0x40u | ar[i]));
        ym_w0((uint8_t)(0x60u + r), dr[i]);
        ym_w0((uint8_t)(0x70u + r), sr[i]);
        ym_w0((uint8_t)(0x80u + r), (uint8_t)(0x20u | rr[i]));
    }
}

static void fm_load_patch_lead(uint8_t ch) {
    static const uint8_t op_off[4] = {0, 8, 4, 12};
    static const uint8_t mul[4] = {2, 1, 1, 1};
    static const uint8_t tl[4]  = {30, 38, 34, 14};
    static const uint8_t ar[4]  = {26, 24, 24, 24};
    static const uint8_t dr[4]  = {6, 8, 6, 5};
    static const uint8_t sr[4]  = {3, 4, 3, 3};
    ym_w0((uint8_t)(0xB0u + ch), 0x2Cu); /* Alg 4 + FB 5 */
    ym_w0((uint8_t)(0xB4u + ch), 0xC0u);
    for (uint8_t i = 0; i < 4; i++) {
        uint8_t r = (uint8_t)(ch + op_off[i]);
        ym_w0((uint8_t)(0x30u + r), mul[i]);
        ym_w0((uint8_t)(0x40u + r), tl[i]);
        ym_w0((uint8_t)(0x50u + r), (uint8_t)(0x40u | ar[i]));
        ym_w0((uint8_t)(0x60u + r), dr[i]);
        ym_w0((uint8_t)(0x70u + r), sr[i]);
        ym_w0((uint8_t)(0x80u + r), 0x36u);
    }
}

static void fm_play_note(uint8_t ch, uint8_t midi_note) {
    ym_w0(0x28u, ch); /* Key off */
    if (midi_note == 0) return;
    uint8_t oct = (uint8_t)(midi_note / 12u);
    uint8_t semi = (uint8_t)(midi_note % 12u);
    if (oct < 1u) oct = 1u;
    if (oct > 7u) oct = 7u;
    uint8_t blk = (uint8_t)(oct - 1u);
    uint16_t f = fm_fnum[semi];
    ym_w0((uint8_t)(0xA4u + ch), (uint8_t)(((blk & 7u) << 3) | ((f >> 8) & 7u)));
    ym_w0((uint8_t)(0xA0u + ch), (uint8_t)(f & 0xFFu));
    ym_w0(0x28u, (uint8_t)(0xF0u | ch)); /* Key on all 4 ops */
}

/* MIDI note numbers: D4=62, F4=65, A4=69, Bb4=70, C5=72, D5=74, E5=76, F5=77, G5=79, A5=81 */
/* Title / Dirtmouth (haunting D-minor waltz, 32 steps) */
static const uint8_t seq_title_lead[32] = {
    74, 0, 77, 0, 81, 0, 79, 0,   77, 0, 76, 0, 74, 0, 72, 0,
    70, 0, 74, 0, 77, 0, 76, 0,   74, 0, 72, 0, 69, 0, 0,  0
};
static const uint8_t seq_title_bass[32] = {
    38, 0, 0, 0, 50, 0, 0, 0,     41, 0, 0, 0, 48, 0, 0, 0,
    46, 0, 0, 0, 45, 0, 0, 0,     38, 0, 0, 0, 45, 0, 0, 0
};

/* Crossroads / Greenpath (mysterious driving minor arp, 32 steps) */
static const uint8_t seq_explore_lead[32] = {
    62, 69, 74, 69, 77, 69, 76, 69,  62, 69, 74, 69, 72, 69, 70, 69,
    67, 74, 79, 74, 77, 74, 76, 74,  65, 72, 77, 72, 76, 72, 69, 0
};
static const uint8_t seq_explore_bass[32] = {
    38, 0, 38, 0, 45, 0, 38, 0,     38, 0, 38, 0, 46, 0, 45, 0,
    43, 0, 43, 0, 46, 0, 43, 0,     41, 0, 41, 0, 45, 0, 40, 0
};

/* False Knight Boss (intense heroic minor riff, 32 steps) */
static const uint8_t seq_boss_lead[32] = {
    62, 62, 74, 0, 70, 74, 77, 0,    76, 74, 72, 70, 69, 72, 74, 0,
    67, 67, 79, 0, 77, 76, 74, 0,    81, 0, 79, 77, 76, 74, 73, 0
};
static const uint8_t seq_boss_bass[32] = {
    38, 38, 50, 38, 38, 38, 50, 38,  46, 46, 58, 46, 45, 45, 57, 45,
    43, 43, 55, 43, 46, 46, 58, 46,  45, 45, 57, 45, 45, 49, 52, 57
};

/* Victory Fanfare (radiant D major/minor triumph, 16 steps) */
static const uint8_t seq_victory_lead[16] = {
    62, 66, 69, 74, 78, 81, 86, 0,   84, 81, 79, 76, 74, 0, 86, 0
};
static const uint8_t seq_victory_bass[16] = {
    38, 0, 45, 0, 50, 0, 54, 0,      48, 0, 43, 0, 38, 0, 50, 0
};

static uint8_t cur_track = TRACK_TITLE;
static uint16_t mus_timer = 0;
static uint8_t mus_step = 0;

static uint8_t active_sfx = SFX_NONE;
static uint8_t sfx_timer = 0;

void audio_init(void) {
    /* Silence PSG */
    psg_write(0x9Fu); psg_write(0xBFu); psg_write(0xDFu); psg_write(0xFFu);

    /* Reset YM2612 timers & key off all 6 channels */
    ym_w0(0x22u, 0x00u);
    ym_w0(0x27u, 0x00u);
    for (uint8_t ch = 0; ch < 3; ch++) {
        ym_w0(0x28u, ch);
        ym_w0(0x28u, (uint8_t)(4u + ch));
    }
    (void)ym_w1;

    fm_load_patch_bell(0);
    fm_load_patch_bass(1);
    fm_load_patch_lead(2);

    cur_track = TRACK_TITLE;
    mus_timer = 0;
    mus_step = 0;
    active_sfx = SFX_NONE;
    sfx_timer = 0;
}

void audio_set_track(uint8_t track) {
    if (cur_track == track) return;
    cur_track = track;
    mus_timer = 0;
    mus_step = 0;
    ym_w0(0x28u, 0x00u);
    ym_w0(0x28u, 0x01u);
    ym_w0(0x28u, 0x02u);
}

void audio_sfx(uint8_t sfx_id) {
    active_sfx = sfx_id;
    sfx_timer = 0;
}

static void tick_sfx(void) {
    if (active_sfx == SFX_NONE) return;
    uint8_t t = sfx_timer++;
    switch (active_sfx) {
        case SFX_SLASH:
            if (t < 6) psg_noise(0x04u, (uint8_t)(2u + t * 2u));
            else { psg_noise(0x04u, 15u); active_sfx = SFX_NONE; }
            break;
        case SFX_JUMP:
            if (t < 8) psg_tone(0, (uint16_t)(260u - t * 18u), (uint8_t)(2u + t));
            else { psg_tone(0, 200u, 15u); active_sfx = SFX_NONE; }
            break;
        case SFX_DASH:
            if (t < 10) psg_noise(0x05u, (uint8_t)(1u + t));
            else { psg_noise(0x05u, 15u); active_sfx = SFX_NONE; }
            break;
        case SFX_HIT:
            if (t < 7) {
                psg_noise(0x06u, (uint8_t)(1u + t * 2u));
                psg_tone(1, (uint16_t)(180u + t * 20u), (uint8_t)(2u + t * 2u));
            } else {
                psg_noise(0x06u, 15u); psg_tone(1, 200u, 15u);
                active_sfx = SFX_NONE;
            }
            break;
        case SFX_POGO:
            if (t < 9) psg_tone(0, (uint16_t)(120u - t * 6u), (uint8_t)(1u + t));
            else { psg_tone(0, 120u, 15u); active_sfx = SFX_NONE; }
            break;
        case SFX_GEO:
            if (t < 4) psg_tone(0, 95u, 2u);
            else if (t < 9) psg_tone(0, 72u, (uint8_t)(2u + (t - 4u) * 2u));
            else { psg_tone(0, 72u, 15u); active_sfx = SFX_NONE; }
            break;
        case SFX_HEAL:
            if (t < 14) psg_tone(0, (uint16_t)(220u - t * 9u), (uint8_t)(3u + (t >> 1)));
            else { psg_tone(0, 100u, 15u); active_sfx = SFX_NONE; }
            break;
        case SFX_FIREBALL:
            if (t < 12) {
                psg_noise(0x05u, (uint8_t)(2u + t));
                psg_tone(1, (uint16_t)(140u + t * 18u), (uint8_t)(2u + t));
            } else {
                psg_noise(0x05u, 15u); psg_tone(1, 200u, 15u);
                active_sfx = SFX_NONE;
            }
            break;
        case SFX_HURT:
            if (t < 14) {
                psg_noise(0x06u, (uint8_t)(1u + t));
                psg_tone(1, (uint16_t)(320u + t * 24u), (uint8_t)(1u + t));
            } else {
                psg_noise(0x06u, 15u); psg_tone(1, 300u, 15u);
                active_sfx = SFX_NONE;
            }
            break;
        case SFX_RELIC:
            if (t < 6) psg_tone(0, 140u, 2u);
            else if (t < 12) psg_tone(0, 112u, 2u);
            else if (t < 20) psg_tone(0, 94u, (uint8_t)(2u + (t - 12u)));
            else { psg_tone(0, 94u, 15u); active_sfx = SFX_NONE; }
            break;
        case SFX_SLAM:
            if (t < 16) {
                psg_noise(0x07u, (uint8_t)(0u + t));
                psg_tone(2, (uint16_t)(420u + t * 22u), (uint8_t)(2u + t));
            } else {
                psg_noise(0x07u, 15u); psg_tone(2, 400u, 15u);
                active_sfx = SFX_NONE;
            }
            break;
        case SFX_BREAK:
            if (t < 10) psg_noise(0x06u, (uint8_t)(1u + t));
            else { psg_noise(0x06u, 15u); active_sfx = SFX_NONE; }
            break;
        default:
            active_sfx = SFX_NONE;
            break;
    }
}

void audio_tick(void) {
    tick_sfx();
    if (cur_track == TRACK_SILENT) return;

    uint8_t step_frames = (cur_track == TRACK_BOSS) ? 8u : (cur_track == TRACK_CROSSROADS ? 10u : 13u);
    if (mus_timer > 0) {
        mus_timer--;
        return;
    }
    mus_timer = step_frames;

    if (cur_track == TRACK_TITLE) {
        uint8_t s = mus_step & 31u;
        uint8_t ln = seq_title_lead[s];
        uint8_t bn = seq_title_bass[s];
        if (ln) fm_play_note(0, ln);
        if (bn) fm_play_note(1, bn);
        mus_step++;
    } else if (cur_track == TRACK_CROSSROADS) {
        uint8_t s = mus_step & 31u;
        uint8_t ln = seq_explore_lead[s];
        uint8_t bn = seq_explore_bass[s];
        if (ln) fm_play_note(0, ln);
        if (bn) fm_play_note(1, bn);
        if ((s & 3u) == 0u && ln) fm_play_note(2, (uint8_t)(ln - 12u));
        mus_step++;
    } else if (cur_track == TRACK_BOSS) {
        uint8_t s = mus_step & 31u;
        uint8_t ln = seq_boss_lead[s];
        uint8_t bn = seq_boss_bass[s];
        if (ln) fm_play_note(2, ln);
        if (bn) fm_play_note(1, bn);
        if ((s & 1u) == 0u && ln) fm_play_note(0, ln);
        mus_step++;
    } else if (cur_track == TRACK_VICTORY) {
        uint8_t s = mus_step & 15u;
        uint8_t ln = seq_victory_lead[s];
        uint8_t bn = seq_victory_bass[s];
        if (ln) fm_play_note(0, ln);
        if (bn) fm_play_note(1, bn);
        mus_step++;
    }
}
#endif
