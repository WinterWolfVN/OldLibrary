#include <arm_neon.h>

extern "C" {

int16x4_t SQRDMLAH_4H(int16x4_t vd, int16x4_t vn, int16x4_t vm) {
    int32x4_t gio32 = vshll_n_s16(vd, 16);           
    int32x4_t kq32  = vqdmlal_s16(gio32, vn, vm);      
    return vqrshrn_n_s32(kq32, 16);                  
}

int16x4_t SQRDMLSH_4H(int16x4_t vd, int16x4_t vn, int16x4_t vm) {
    int32x4_t gio32 = vshll_n_s16(vd, 16);            
    int32x4_t kq32  = vqdmlsl_s16(gio32, vn, vm);   
    return vqrshrn_n_s32(kq32, 16);                   
}

int16x8_t SQRDMLAH_8H(int16x8_t vd, int16x8_t vn, int16x8_t vm) {
    int16x4_t lo = SQRDMLAH_4H(vget_low_s16(vd),  vget_low_s16(vn),  vget_low_s16(vm));
    int16x4_t hi = SQRDMLAH_4H(vget_high_s16(vd), vget_high_s16(vn), vget_high_s16(vm));
    return vcombine_s16(lo, hi);
}

int16x8_t SQRDMLSH_8H(int16x8_t vd, int16x8_t vn, int16x8_t vm) {
    int16x4_t lo = SQRDMLSH_4H(vget_low_s16(vd),  vget_low_s16(vn),  vget_low_s16(vm));
    int16x4_t hi = SQRDMLSH_4H(vget_high_s16(vd), vget_high_s16(vn), vget_high_s16(vm));
    return vcombine_s16(lo, hi);
}

}