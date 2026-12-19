#include <arm_neon.h>

extern "C" {

int32x4_t SDOT(int32x4_t vd, int8x16_t vn, int8x16_t vm) {
    int16x8_t m0 = vmull_s8(vget_low_s8(vn), vget_low_s8(vm));
    int16x8_t m1 = vmull_high_s8(vn, vm);
    int32x4_t s0 = vpaddlq_s16(m0);
    int32x4_t s1 = vpaddlq_s16(m1);
    return vaddq_s32(vd, vpaddq_s32(s0, s1));
}

uint32x4_t UDOT(uint32x4_t vd, uint8x16_t vn, uint8x16_t vm) {
    uint16x8_t m0 = vmull_u8(vget_low_u8(vn), vget_low_u8(vm));
    uint16x8_t m1 = vmull_high_u8(vn, vm);
    uint32x4_t s0 = vpaddlq_u16(m0);
    uint32x4_t s1 = vpaddlq_u16(m1);
    return vaddq_u32(vd, vpaddq_u32(s0, s1));
}

}
