#include <stdint.h>

template <typename T>
static inline T lse_max(T xs, T* xn) {
    if (!xn) return 0;
    T cu = __atomic_load_n(xn, __ATOMIC_RELAXED);
    while (true) {
        T moi = (xs > cu) ? xs : cu;
        if (__atomic_compare_exchange_n(xn, &cu, moi, true, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST))
            return cu;
    }
}

template <typename T>
static inline T lse_min(T xs, T* xn) {
    if (!xn) return 0;
    T cu = __atomic_load_n(xn, __ATOMIC_RELAXED);
    while (true) {
        T moi = (xs < cu) ? xs : cu;
        if (__atomic_compare_exchange_n(xn, &cu, moi, true, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST))
            return cu;
    }
}

struct Pair32 { uint32_t v0, v1; };
struct Pair64 { uint64_t v0, v1; };

extern "C" {

int8_t  LDADD_B(int8_t  ws, int8_t*  xn) { return xn ? __atomic_fetch_add(xn, ws, __ATOMIC_SEQ_CST) : 0; }
int16_t LDADD_H(int16_t ws, int16_t* xn) { return xn ? __atomic_fetch_add(xn, ws, __ATOMIC_SEQ_CST) : 0; }
int32_t LDADD_W(int32_t ws, int32_t* xn) { return xn ? __atomic_fetch_add(xn, ws, __ATOMIC_SEQ_CST) : 0; }
int64_t LDADD_X(int64_t xs, int64_t* xn) { return xn ? __atomic_fetch_add(xn, xs, __ATOMIC_SEQ_CST) : 0; }

uint8_t  LDCLR_B(uint8_t  ws, uint8_t*  xn) { return xn ? __atomic_fetch_and(xn, (uint8_t)~ws,  __ATOMIC_SEQ_CST) : 0; }
uint16_t LDCLR_H(uint16_t ws, uint16_t* xn) { return xn ? __atomic_fetch_and(xn, (uint16_t)~ws, __ATOMIC_SEQ_CST) : 0; }
uint32_t LDCLR_W(uint32_t ws, uint32_t* xn) { return xn ? __atomic_fetch_and(xn, ~ws,           __ATOMIC_SEQ_CST) : 0; }
uint64_t LDCLR_X(uint64_t xs, uint64_t* xn) { return xn ? __atomic_fetch_and(xn, ~xs,           __ATOMIC_SEQ_CST) : 0; }

uint8_t  LDEOR_B(uint8_t  ws, uint8_t*  xn) { return xn ? __atomic_fetch_xor(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint16_t LDEOR_H(uint16_t ws, uint16_t* xn) { return xn ? __atomic_fetch_xor(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint32_t LDEOR_W(uint32_t ws, uint32_t* xn) { return xn ? __atomic_fetch_xor(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint64_t LDEOR_X(uint64_t xs, uint64_t* xn) { return xn ? __atomic_fetch_xor(xn, xs, __ATOMIC_SEQ_CST) : 0; }

uint8_t  LDSET_B(uint8_t  ws, uint8_t*  xn) { return xn ? __atomic_fetch_or(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint16_t LDSET_H(uint16_t ws, uint16_t* xn) { return xn ? __atomic_fetch_or(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint32_t LDSET_W(uint32_t ws, uint32_t* xn) { return xn ? __atomic_fetch_or(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint64_t LDSET_X(uint64_t xs, uint64_t* xn) { return xn ? __atomic_fetch_or(xn, xs, __ATOMIC_SEQ_CST) : 0; }

uint8_t  SWP_B(uint8_t  ws, uint8_t*  xn) { return xn ? __atomic_exchange_n(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint16_t SWP_H(uint16_t ws, uint16_t* xn) { return xn ? __atomic_exchange_n(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint32_t SWP_W(uint32_t ws, uint32_t* xn) { return xn ? __atomic_exchange_n(xn, ws, __ATOMIC_SEQ_CST) : 0; }
uint64_t SWP_X(uint64_t xs, uint64_t* xn) { return xn ? __atomic_exchange_n(xn, xs, __ATOMIC_SEQ_CST) : 0; }

uint8_t  CAS_B(uint8_t  ws, uint8_t  wt, uint8_t*  xn) { if (!xn) return 0; __atomic_compare_exchange_n(xn, &ws, wt, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST); return ws; }
uint16_t CAS_H(uint16_t ws, uint16_t wt, uint16_t* xn) { if (!xn) return 0; __atomic_compare_exchange_n(xn, &ws, wt, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST); return ws; }
uint32_t CAS_W(uint32_t ws, uint32_t wt, uint32_t* xn) { if (!xn) return 0; __atomic_compare_exchange_n(xn, &ws, wt, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST); return ws; }
uint64_t CAS_X(uint64_t xs, uint64_t xt, uint64_t* xn) { if (!xn) return 0; __atomic_compare_exchange_n(xn, &xs, xt, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST); return xs; }

Pair32 CASP_W(uint32_t ws0, uint32_t ws1, uint32_t wt0, uint32_t wt1, uint32_t* xn) {
    if (!xn) return {0, 0};
    uint64_t cu  = ((uint64_t)ws1 << 32) | ws0;
    uint64_t moi = ((uint64_t)wt1 << 32) | wt0;
    __atomic_compare_exchange_n((uint64_t*)xn, &cu, moi, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST);
    return {(uint32_t)cu, (uint32_t)(cu >> 32)};
}

Pair64 CASP_X(uint64_t xs0, uint64_t xs1, uint64_t xt0, uint64_t xt1, uint64_t* xn) {
    if (!xn) return {0, 0};
    uint64_t cu0, cu1;
    uint32_t fail;
    asm volatile(
        "mov   x14, %6\n"
        "mov   x15, %7\n"
        "1:\n"
        "ldaxp %0, %1, [%3]\n"
        "cmp   %0, %4\n"
        "ccmp  %1, %5, #0, eq\n"
        "b.ne  2f\n"
        "stlxp %w2, x14, x15, [%3]\n"
        "cbnz  %w2, 1b\n"
        "b     3f\n"
        "2:\n"
        "clrex\n"
        "3:\n"
        : "=&r"(cu0), "=&r"(cu1), "=&r"(fail)
        : "r"(xn), "r"(xs0), "r"(xs1), "r"(xt0), "r"(xt1)
        : "x14", "x15", "cc", "memory"
    );
    return {cu0, cu1};
}

int8_t  LDSMAX_B(int8_t  ws, int8_t*  xn) { return lse_max(ws, xn); }
int16_t LDSMAX_H(int16_t ws, int16_t* xn) { return lse_max(ws, xn); }
int32_t LDSMAX_W(int32_t ws, int32_t* xn) { return lse_max(ws, xn); }
int64_t LDSMAX_X(int64_t xs, int64_t* xn) { return lse_max(xs, xn); }

int8_t  LDSMIN_B(int8_t  ws, int8_t*  xn) { return lse_min(ws, xn); }
int16_t LDSMIN_H(int16_t ws, int16_t* xn) { return lse_min(ws, xn); }
int32_t LDSMIN_W(int32_t ws, int32_t* xn) { return lse_min(ws, xn); }
int64_t LDSMIN_X(int64_t xs, int64_t* xn) { return lse_min(xs, xn); }

uint8_t  LDUMAX_B(uint8_t  ws, uint8_t*  xn) { return lse_max(ws, xn); }
uint16_t LDUMAX_H(uint16_t ws, uint16_t* xn) { return lse_max(ws, xn); }
uint32_t LDUMAX_W(uint32_t ws, uint32_t* xn) { return lse_max(ws, xn); }
uint64_t LDUMAX_X(uint64_t xs, uint64_t* xn) { return lse_max(xs, xn); }

uint8_t  LDUMIN_B(uint8_t  ws, uint8_t*  xn) { return lse_min(ws, xn); }
uint16_t LDUMIN_H(uint16_t ws, uint16_t* xn) { return lse_min(ws, xn); }
uint32_t LDUMIN_W(uint32_t ws, uint32_t* xn) { return lse_min(ws, xn); }
uint64_t LDUMIN_X(uint64_t xs, uint64_t* xn) { return lse_min(xs, xn); }

}