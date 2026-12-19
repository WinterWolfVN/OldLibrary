#include <arm_neon.h>
#include <stdint.h>
#include <string.h>

typedef uint16_t   bf16_t;
typedef uint16x4_t bf16x4_t;
typedef uint16x8_t bf16x8_t;

static inline float32x4_t bf16_to_f32(bf16x4_t v) {
    uint32x4_t bits32 = vshll_n_u16(v, 16);      
    return vreinterpretq_f32_u32(bits32);       
}

extern "C" {

bf16_t BFCVT(float sn) {
    uint32_t bits32;
    memcpy(&bits32, &sn, 4);                     
    return (bf16_t)(bits32 >> 16);               
}

bf16x4_t BFCVTN(float32x4_t vn) {
    uint32x4_t bits32 = vreinterpretq_u32_f32(vn);
    return vshrn_n_u32(bits32, 16);             
}

float32x4_t BFDOT(float32x4_t vd, bf16x8_t vn, bf16x8_t vm) {   
    float32x4_t a0 = bf16_to_f32(vget_low_u16(vn));
    float32x4_t b0 = bf16_to_f32(vget_low_u16(vm));
    float32x4_t a1 = bf16_to_f32(vget_high_u16(vn));
    float32x4_t b1 = bf16_to_f32(vget_high_u16(vm));

    float32x4_t mul0 = vmulq_f32(a0, b0);
    float32x4_t mul1 = vmulq_f32(a1, b1);
    
    return vaddq_f32(vd, vpaddq_f32(mul0, mul1));
}

}