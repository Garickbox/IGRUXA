/* Minimal freestanding 32-bit integer helpers for MC68000 with -nostdlib */
#ifdef __m68k__
#include <stdint.h>

uint32_t __mulsi3(uint32_t a, uint32_t b) {
    uint32_t res = 0;
    while (b) {
        if (b & 1u) res += a;
        a <<= 1;
        b >>= 1;
    }
    return res;
}

uint32_t __udivsi3(uint32_t n, uint32_t d) {
    if (d == 0) return 0;
    uint32_t q = 0, r = 0;
    for (int i = 31; i >= 0; i--) {
        r = (r << 1) | ((n >> i) & 1u);
        if (r >= d) {
            r -= d;
            q |= (1u << i);
        }
    }
    return q;
}

uint32_t __umodsi3(uint32_t n, uint32_t d) {
    if (d == 0) return 0;
    uint32_t r = 0;
    for (int i = 31; i >= 0; i--) {
        r = (r << 1) | ((n >> i) & 1u);
        if (r >= d) r -= d;
    }
    return r;
}

int32_t __divsi3(int32_t a, int32_t b) {
    int neg = ((a < 0) ^ (b < 0));
    uint32_t ua = (a < 0) ? (uint32_t)(-(a + 1)) + 1u : (uint32_t)a;
    uint32_t ub = (b < 0) ? (uint32_t)(-(b + 1)) + 1u : (uint32_t)b;
    uint32_t uq = __udivsi3(ua, ub);
    return neg ? -(int32_t)uq : (int32_t)uq;
}

int32_t __modsi3(int32_t a, int32_t b) {
    int neg = (a < 0);
    uint32_t ua = (a < 0) ? (uint32_t)(-(a + 1)) + 1u : (uint32_t)a;
    uint32_t ub = (b < 0) ? (uint32_t)(-(b + 1)) + 1u : (uint32_t)b;
    uint32_t ur = __umodsi3(ua, ub);
    return neg ? -(int32_t)ur : (int32_t)ur;
}
#endif
