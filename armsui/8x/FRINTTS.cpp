#include <arm_neon.h>
#include <cmath>

static inline float clamp_scalar_float(float rounded, float lower_bound, float upper_bound) {
    bool in_range = (rounded >= lower_bound) && (rounded < upper_bound);
    return in_range ? rounded : lower_bound;
}

static inline double clamp_scalar_double(double rounded, double lower_bound, double upper_bound) {
    bool in_range = (rounded >= lower_bound) && (rounded < upper_bound);
    return in_range ? rounded : lower_bound;
}

static inline float32x2_t clamp_vector_2s(float32x2_t rounded, float lower_value, float upper_value) {
    float32x2_t lower_bound = vdup_n_f32(lower_value);
    float32x2_t upper_bound = vdup_n_f32(upper_value);
    uint32x2_t in_range_mask = vand_u32(vcge_f32(rounded, lower_bound), vclt_f32(rounded, upper_bound));
    return vbsl_f32(in_range_mask, rounded, lower_bound);
}

static inline float32x4_t clamp_vector_4s(float32x4_t rounded, float lower_value, float upper_value) {
    float32x4_t lower_bound = vdupq_n_f32(lower_value);
    float32x4_t upper_bound = vdupq_n_f32(upper_value);
    uint32x4_t in_range_mask = vandq_u32(vcgeq_f32(rounded, lower_bound), vcltq_f32(rounded, upper_bound));
    return vbslq_f32(in_range_mask, rounded, lower_bound);
}

static inline float64x2_t clamp_vector_2d(float64x2_t rounded, double lower_value, double upper_value) {
    float64x2_t lower_bound = vdupq_n_f64(lower_value);
    float64x2_t upper_bound = vdupq_n_f64(upper_value);
    uint64x2_t in_range_mask = vandq_u64(vcgeq_f64(rounded, lower_bound), vcltq_f64(rounded, upper_bound));
    return vbslq_f64(in_range_mask, rounded, lower_bound);
}

extern "C" {

constexpr float min_signed_32_float = -2147483648.0f;
constexpr float max_exclusive_32_float = 2147483648.0f;
constexpr float min_signed_64_float = -9223372036854775808.0f;
constexpr float max_exclusive_64_float = 9223372036854775808.0f;

constexpr double min_signed_32_double = -2147483648.0;
constexpr double max_exclusive_32_double = 2147483648.0;
constexpr double min_signed_64_double = -9223372036854775808.0;
constexpr double max_exclusive_64_double = 9223372036854775808.0;

float FRINT32Z_S(float input) {
    return clamp_scalar_float(std::truncf(input), min_signed_32_float, max_exclusive_32_float);
}

float FRINT32X_S(float input) {
    return clamp_scalar_float(std::rintf(input), min_signed_32_float, max_exclusive_32_float);
}

float FRINT64Z_S(float input) {
    return clamp_scalar_float(std::truncf(input), min_signed_64_float, max_exclusive_64_float);
}

float FRINT64X_S(float input) {
    return clamp_scalar_float(std::rintf(input), min_signed_64_float, max_exclusive_64_float);
}

double FRINT32Z_D(double input) {
    return clamp_scalar_double(std::trunc(input), min_signed_32_double, max_exclusive_32_double);
}

double FRINT32X_D(double input) {
    return clamp_scalar_double(std::rint(input), min_signed_32_double, max_exclusive_32_double);
}

double FRINT64Z_D(double input) {
    return clamp_scalar_double(std::trunc(input), min_signed_64_double, max_exclusive_64_double);
}

double FRINT64X_D(double input) {
    return clamp_scalar_double(std::rint(input), min_signed_64_double, max_exclusive_64_double);
}

float32x2_t FRINT32Z_2S(float32x2_t input) {
    return clamp_vector_2s(vrnd_f32(input), min_signed_32_float, max_exclusive_32_float);
}

float32x2_t FRINT32X_2S(float32x2_t input) {
    return clamp_vector_2s(vrndi_f32(input), min_signed_32_float, max_exclusive_32_float);
}

float32x2_t FRINT64Z_2S(float32x2_t input) {
    return clamp_vector_2s(vrnd_f32(input), min_signed_64_float, max_exclusive_64_float);
}

float32x2_t FRINT64X_2S(float32x2_t input) {
    return clamp_vector_2s(vrndi_f32(input), min_signed_64_float, max_exclusive_64_float);
}

float32x4_t FRINT32Z_4S(float32x4_t input) {
    return clamp_vector_4s(vrndq_f32(input), min_signed_32_float, max_exclusive_32_float);
}

float32x4_t FRINT32X_4S(float32x4_t input) {
    return clamp_vector_4s(vrndiq_f32(input), min_signed_32_float, max_exclusive_32_float);
}

float32x4_t FRINT64Z_4S(float32x4_t input) {
    return clamp_vector_4s(vrndq_f32(input), min_signed_64_float, max_exclusive_64_float);
}

float32x4_t FRINT64X_4S(float32x4_t input) {
    return clamp_vector_4s(vrndiq_f32(input), min_signed_64_float, max_exclusive_64_float);
}

float64x2_t FRINT32Z_2D(float64x2_t input) {
    return clamp_vector_2d(vrndq_f64(input), min_signed_32_double, max_exclusive_32_double);
}

float64x2_t FRINT32X_2D(float64x2_t input) {
    return clamp_vector_2d(vrndiq_f64(input), min_signed_32_double, max_exclusive_32_double);
}

float64x2_t FRINT64Z_2D(float64x2_t input) {
    return clamp_vector_2d(vrndq_f64(input), min_signed_64_double, max_exclusive_64_double);
}

float64x2_t FRINT64X_2D(float64x2_t input) {
    return clamp_vector_2d(vrndiq_f64(input), min_signed_64_double, max_exclusive_64_double);
}

}