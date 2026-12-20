#include <arm_neon.h>

extern "C" {

float32x4_t FMLAL(float32x4_t vd, float16x4_t vn, float16x4_t vm) {
    return vfmaq_f32(vd, vcvt_f32_f16(vn), vcvt_f32_f16(vm));
}

float32x4_t FMLAL2(float32x4_t vd, float16x8_t vn, float16x8_t vm) {
    return vfmaq_f32(vd, vcvt_high_f32_f16(vn), vcvt_high_f32_f16(vm));
}

float32x4_t FMLSL(float32x4_t vd, float16x4_t vn, float16x4_t vm) {
    return vfmsq_f32(vd, vcvt_f32_f16(vn), vcvt_f32_f16(vm));
}

float32x4_t FMLSL2(float32x4_t vd, float16x8_t vn, float16x8_t vm) {
    return vfmsq_f32(vd, vcvt_high_f32_f16(vn), vcvt_high_f32_f16(vm));
}

}