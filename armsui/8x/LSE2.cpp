#include <arm_neon.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

struct Pair32 { uint32_t first, second; };
struct Pair64 { uint64_t first, second; };

struct alignas(64) CacheAlignedLock {
    uint8_t locked;
};

static CacheAlignedLock lock_table[64] = {};

static inline void lock_granule(const void* address, size_t byte_count, unsigned& first_slot, unsigned& second_slot) {
    uintptr_t raw_address = (uintptr_t)address;
    first_slot  = (raw_address >> 4) & 63;
    second_slot = ((raw_address + byte_count - 1) >> 4) & 63;

    unsigned low_slot  = (first_slot < second_slot) ? first_slot : second_slot;
    unsigned high_slot = (first_slot < second_slot) ? second_slot : first_slot;

    while (__atomic_test_and_set(&lock_table[low_slot].locked, __ATOMIC_ACQUIRE)) {
        asm volatile("yield");
    }
    if (low_slot != high_slot) {
        while (__atomic_test_and_set(&lock_table[high_slot].locked, __ATOMIC_ACQUIRE)) {
            asm volatile("yield");
        }
    }
}

static inline void unlock_granule(unsigned first_slot, unsigned second_slot) {
    unsigned low_slot  = (first_slot < second_slot) ? first_slot : second_slot;
    unsigned high_slot = (first_slot < second_slot) ? second_slot : first_slot;

    if (low_slot != high_slot) {
        __atomic_clear(&lock_table[high_slot].locked, __ATOMIC_RELEASE);
    }
    __atomic_clear(&lock_table[low_slot].locked, __ATOMIC_RELEASE);
}


static inline bool compare_exchange_128(uint64_t* aligned_base, __uint128_t* expected_block, __uint128_t desired_block) {
    uint64_t expected_low  = (uint64_t)(*expected_block);
    uint64_t expected_high = (uint64_t)(*expected_block >> 64);
    uint64_t desired_low   = (uint64_t)desired_block;
    uint64_t desired_high  = (uint64_t)(desired_block >> 64);
    uint64_t current_low, current_high;
    uint32_t failed;

    asm volatile(
        "1:\n" 
        "ldaxp %0, %1, [%3]\n"
        "cmp   %0, %4\n"
        "ccmp  %1, %5, #0, eq\n"
        "b.ne  2f\n"
        "stlxp %w2, %6, %7, [%3]\n"
        "cbnz  %w2, 1b\n"
        "b     3f\n"
        "2:\n"
        "clrex\n"
        "mov   %w2, #1\n"
        "3:\n"
        : "=&r"(current_low), "=&r"(current_high), "=&r"(failed)
        : "r"(aligned_base), "r"(expected_low), "r"(expected_high),
          "r"(desired_low), "r"(desired_high)
        : "cc", "memory"
    );

    *expected_block = ((__uint128_t)current_high << 64) | current_low;
    return failed == 0;
}

// Hardware 16-byte atomic store (requires 16-byte aligned base)
static inline void store_128(uint64_t* aligned_base, uint64_t low_part, uint64_t high_part) {
    uint64_t discard_low, discard_high;
    uint32_t failed;

    asm volatile(
        "1:\n"
        "ldaxp %0, %1, [%3]\n"
        "stlxp %w2, %4, %5, [%3]\n"
        "cbnz  %w2, 1b\n"
        : "=&r"(discard_low), "=&r"(discard_high), "=&r"(failed)
        : "r"(aligned_base), "r"(low_part), "r"(high_part)
        : "memory"
    );
}

enum AtomicOperation {
    OP_ADD,
    OP_CLEAR,
    OP_XOR,
    OP_SET,
    OP_SWAP,
    OP_CAS,
    OP_MAX,
    OP_MIN
};

template <typename ValueType, typename UnsignedType>
static inline ValueType apply_operation(AtomicOperation operation, ValueType current_value, ValueType source_value, ValueType target_value) {
    switch (operation) {
        case OP_ADD:   return (ValueType)((UnsignedType)current_value + (UnsignedType)source_value);
        case OP_CLEAR: return (ValueType)((UnsignedType)current_value & ~(UnsignedType)source_value);
        case OP_XOR:   return (ValueType)((UnsignedType)current_value ^ (UnsignedType)source_value);
        case OP_SET:   return (ValueType)((UnsignedType)current_value | (UnsignedType)source_value);
        case OP_SWAP:  return source_value;
        case OP_CAS:   return (current_value == source_value) ? target_value : current_value;
        case OP_MAX:   return (source_value > current_value) ? source_value : current_value;
        case OP_MIN:   return (source_value < current_value) ? source_value : current_value;
    }
    return current_value;
}

template <typename ValueType, typename UnsignedType>
static inline ValueType atomic_op(AtomicOperation operation, ValueType source_value, ValueType target_value, ValueType* address) {
    if (!address) return 0;

    // Fast path: naturally aligned -> direct hardware LL/SC atomic
    if (((uintptr_t)address & (sizeof(ValueType) - 1)) == 0) {
        switch (operation) {
            case OP_ADD:
                return __atomic_fetch_add(address, source_value, __ATOMIC_SEQ_CST);
            case OP_CLEAR:
                return (ValueType)__atomic_fetch_and((UnsignedType*)address, (UnsignedType)~(UnsignedType)source_value, __ATOMIC_SEQ_CST);
            case OP_XOR:
                return (ValueType)__atomic_fetch_xor((UnsignedType*)address, (UnsignedType)source_value, __ATOMIC_SEQ_CST);
            case OP_SET:
                return (ValueType)__atomic_fetch_or((UnsignedType*)address, (UnsignedType)source_value, __ATOMIC_SEQ_CST);
            case OP_SWAP:
                return __atomic_exchange_n(address, source_value, __ATOMIC_SEQ_CST);
            case OP_CAS:
                __atomic_compare_exchange_n(address, &source_value, target_value, false, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST);
                return source_value;
            case OP_MAX:
            case OP_MIN: {
                ValueType current_value = __atomic_load_n(address, __ATOMIC_RELAXED);
                while (true) {
                    ValueType next_value = apply_operation<ValueType, UnsignedType>(operation, current_value, source_value, target_value);
                    if (__atomic_compare_exchange_n(address, &current_value, next_value, true, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST)) {
                        return current_value;
                    }
                }
            }
        }
    }

    // Slow path: unaligned address
    unsigned first_slot, second_slot;
    lock_granule(address, sizeof(ValueType), first_slot, second_slot);
    uintptr_t byte_offset = (uintptr_t)address & 15;
    ValueType previous_value = 0;

    if (byte_offset + sizeof(ValueType) <= 16) {
        // Fits inside a single 16-byte granule -> align down and update atomically via 128-bit CAS
        uint64_t* aligned_base = (uint64_t*)((uintptr_t)address & ~15ULL);
        unsigned bit_shift = (unsigned)(byte_offset * 8);
        __uint128_t field_mask = (((__uint128_t)1 << (sizeof(ValueType) * 8)) - 1) << bit_shift;
        __uint128_t current_block;
        memcpy(&current_block, aligned_base, 16);

        while (true) {
            ValueType current_value = (ValueType)(UnsignedType)(current_block >> bit_shift);
            if (operation == OP_CAS && current_value != source_value) {
                previous_value = current_value;
                break;
            }
            ValueType next_value = apply_operation<ValueType, UnsignedType>(
                operation, current_value, source_value, target_value);
            __uint128_t updated_block =
                (current_block & ~field_mask) | ((__uint128_t)(UnsignedType)next_value << bit_shift);

            if (compare_exchange_128(aligned_base, &current_block, updated_block)) {
                previous_value = current_value;
                break;
            }
        }
    } else {
        // Crosses a 16-byte boundary -> protected by lock_table
        ValueType current_value;
        memcpy(&current_value, address, sizeof(ValueType));
        if (operation != OP_CAS || current_value == source_value) {
            ValueType next_value = apply_operation<ValueType, UnsignedType>(
                operation, current_value, source_value, target_value);
            memcpy(address, &next_value, sizeof(ValueType));
            __atomic_thread_fence(__ATOMIC_SEQ_CST);
        }
        previous_value = current_value;
    }

    unlock_granule(first_slot, second_slot);
    return previous_value;
}

template <typename ValueType>
static inline ValueType atomic_load(const ValueType* address) {
    if (!address) return 0;
    if (((uintptr_t)address & (sizeof(ValueType) - 1)) == 0) {
        return __atomic_load_n(address, __ATOMIC_RELAXED);
    }

    unsigned first_slot, second_slot;
    lock_granule(address, sizeof(ValueType), first_slot, second_slot);
    ValueType result;
    memcpy(&result, address, sizeof(ValueType));
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    unlock_granule(first_slot, second_slot);
    return result;
}

template <typename ValueType, typename UnsignedType>
static inline void atomic_store(ValueType value, ValueType* address) {
    if (!address) return;
    if (((uintptr_t)address & (sizeof(ValueType) - 1)) == 0) {
        __atomic_store_n(address, value, __ATOMIC_RELAXED);
        return;
    }
    if (((uintptr_t)address & 15) + sizeof(ValueType) <= 16) {
        atomic_op<ValueType, UnsignedType>(OP_SWAP, value, 0, address);
        return;
    }

    unsigned first_slot, second_slot;
    lock_granule(address, sizeof(ValueType), first_slot, second_slot);
    memcpy(address, &value, sizeof(ValueType));
    __atomic_thread_fence(__ATOMIC_RELEASE);
    unlock_granule(first_slot, second_slot);
}

extern "C" {

uint64x2_t LDR_Q(const void* address) {
    if (!address) return vdupq_n_u64(0);
    unsigned first_slot, second_slot;
    lock_granule(address, 16, first_slot, second_slot);
    uint64x2_t result = vreinterpretq_u64_u8(vld1q_u8((const uint8_t*)address));
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    unlock_granule(first_slot, second_slot);
    return result;
}

void STR_Q(uint64x2_t value, void* address) {
    if (!address) return;
    unsigned first_slot, second_slot;
    lock_granule(address, 16, first_slot, second_slot);
    if (((uintptr_t)address & 15) == 0) {
        store_128((uint64_t*)address, vgetq_lane_u64(value, 0), vgetq_lane_u64(value, 1));
    } else {
        vst1q_u8((uint8_t*)address, vreinterpretq_u8_u64(value));
        __atomic_thread_fence(__ATOMIC_RELEASE);
    }
    unlock_granule(first_slot, second_slot);
}

Pair32 LDP_W(const uint32_t* address) {
    if (!address) return {0, 0};
    if (((uintptr_t)address & 7) == 0) {
        uint64_t packed = __atomic_load_n((const uint64_t*)address, __ATOMIC_ACQUIRE);
        return {(uint32_t)packed, (uint32_t)(packed >> 32)};
    }
    unsigned first_slot, second_slot;
    lock_granule(address, 8, first_slot, second_slot);
    Pair32 result;
    memcpy(&result, address, 8);
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    unlock_granule(first_slot, second_slot);
    return result;
}

void STP_W(uint32_t first_value, uint32_t second_value, uint32_t* address) {
    if (!address) return;
    uint64_t packed = ((uint64_t)second_value << 32) | first_value;
    atomic_store<uint64_t, uint64_t>(packed, (uint64_t*)address);
}

Pair64 LDP_X(const uint64_t* address) {
    if (!address) return {0, 0};
    unsigned first_slot, second_slot;
    lock_granule(address, 16, first_slot, second_slot);
    Pair64 result;
    memcpy(&result, address, 16);
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    unlock_granule(first_slot, second_slot);
    return result;
}

void STP_X(uint64_t first_value, uint64_t second_value, uint64_t* address) {
    if (!address) return;
    unsigned first_slot, second_slot;
    lock_granule(address, 16, first_slot, second_slot);
    if (((uintptr_t)address & 15) == 0) {
        store_128(address, first_value, second_value);
    } else {
        Pair64 pair = {first_value, second_value};
        memcpy(address, &pair, 16);
        __atomic_thread_fence(__ATOMIC_RELEASE);
    }
    unlock_granule(first_slot, second_slot);
}

uint16_t LDR_H(const uint16_t* address) { return atomic_load(address); }
uint32_t LDR_W(const uint32_t* address) { return atomic_load(address); }
uint64_t LDR_X(const uint64_t* address) { return atomic_load(address); }

void STR_H(uint16_t value, uint16_t* address) { atomic_store<uint16_t, uint16_t>(value, address); }
void STR_W(uint32_t value, uint32_t* address) { atomic_store<uint32_t, uint32_t>(value, address); }
void STR_X(uint64_t value, uint64_t* address) { atomic_store<uint64_t, uint64_t>(value, address); }

int8_t  LDADD_B(int8_t  value, int8_t*  address) { return atomic_op<int8_t,  uint8_t> (OP_ADD, value, 0, address); }
int16_t LDADD_H(int16_t value, int16_t* address) { return atomic_op<int16_t, uint16_t>(OP_ADD, value, 0, address); }
int32_t LDADD_W(int32_t value, int32_t* address) { return atomic_op<int32_t, uint32_t>(OP_ADD, value, 0, address); }
int64_t LDADD_X(int64_t value, int64_t* address) { return atomic_op<int64_t, uint64_t>(OP_ADD, value, 0, address); }

uint8_t  LDCLR_B(uint8_t  mask, uint8_t*  address) { return atomic_op<uint8_t,  uint8_t> (OP_CLEAR, mask, 0, address); }
uint16_t LDCLR_H(uint16_t mask, uint16_t* address) { return atomic_op<uint16_t, uint16_t>(OP_CLEAR, mask, 0, address); }
uint32_t LDCLR_W(uint32_t mask, uint32_t* address) { return atomic_op<uint32_t, uint32_t>(OP_CLEAR, mask, 0, address); }
uint64_t LDCLR_X(uint64_t mask, uint64_t* address) { return atomic_op<uint64_t, uint64_t>(OP_CLEAR, mask, 0, address); }

uint8_t  LDEOR_B(uint8_t  mask, uint8_t*  address) { return atomic_op<uint8_t,  uint8_t> (OP_XOR, mask, 0, address); }
uint16_t LDEOR_H(uint16_t mask, uint16_t* address) { return atomic_op<uint16_t, uint16_t>(OP_XOR, mask, 0, address); }
uint32_t LDEOR_W(uint32_t mask, uint32_t* address) { return atomic_op<uint32_t, uint32_t>(OP_XOR, mask, 0, address); }
uint64_t LDEOR_X(uint64_t mask, uint64_t* address) { return atomic_op<uint64_t, uint64_t>(OP_XOR, mask, 0, address); }

uint8_t  LDSET_B(uint8_t  mask, uint8_t*  address) { return atomic_op<uint8_t,  uint8_t> (OP_SET, mask, 0, address); }
uint16_t LDSET_H(uint16_t mask, uint16_t* address) { return atomic_op<uint16_t, uint16_t>(OP_SET, mask, 0, address); }
uint32_t LDSET_W(uint32_t mask, uint32_t* address) { return atomic_op<uint32_t, uint32_t>(OP_SET, mask, 0, address); }
uint64_t LDSET_X(uint64_t mask, uint64_t* address) { return atomic_op<uint64_t, uint64_t>(OP_SET, mask, 0, address); }

uint8_t  SWP_B(uint8_t  value, uint8_t*  address) { return atomic_op<uint8_t,  uint8_t> (OP_SWAP, value, 0, address); }
uint16_t SWP_H(uint16_t value, uint16_t* address) { return atomic_op<uint16_t, uint16_t>(OP_SWAP, value, 0, address); }
uint32_t SWP_W(uint32_t value, uint32_t* address) { return atomic_op<uint32_t, uint32_t>(OP_SWAP, value, 0, address); }
uint64_t SWP_X(uint64_t value, uint64_t* address) { return atomic_op<uint64_t, uint64_t>(OP_SWAP, value, 0, address); }

uint8_t  CAS_B(uint8_t  expected, uint8_t  desired, uint8_t*  address) { return atomic_op<uint8_t,  uint8_t> (OP_CAS, expected, desired, address); }
uint16_t CAS_H(uint16_t expected, uint16_t desired, uint16_t* address) { return atomic_op<uint16_t, uint16_t>(OP_CAS, expected, desired, address); }
uint32_t CAS_W(uint32_t expected, uint32_t desired, uint32_t* address) { return atomic_op<uint32_t, uint32_t>(OP_CAS, expected, desired, address); }
uint64_t CAS_X(uint64_t expected, uint64_t desired, uint64_t* address) { return atomic_op<uint64_t, uint64_t>(OP_CAS, expected, desired, address); }

int8_t  LDSMAX_B(int8_t  value, int8_t*  address) { return atomic_op<int8_t,  uint8_t> (OP_MAX, value, 0, address); }
int16_t LDSMAX_H(int16_t value, int16_t* address) { return atomic_op<int16_t, uint16_t>(OP_MAX, value, 0, address); }
int32_t LDSMAX_W(int32_t value, int32_t* address) { return atomic_op<int32_t, uint32_t>(OP_MAX, value, 0, address); }
int64_t LDSMAX_X(int64_t value, int64_t* address) { return atomic_op<int64_t, uint64_t>(OP_MAX, value, 0, address); }

int8_t  LDSMIN_B(int8_t  value, int8_t*  address) { return atomic_op<int8_t,  uint8_t> (OP_MIN, value, 0, address); }
int16_t LDSMIN_H(int16_t value, int16_t* address) { return atomic_op<int16_t, uint16_t>(OP_MIN, value, 0, address); }
int32_t LDSMIN_W(int32_t value, int32_t* address) { return atomic_op<int32_t, uint32_t>(OP_MIN, value, 0, address); }
int64_t LDSMIN_X(int64_t value, int64_t* address) { return atomic_op<int64_t, uint64_t>(OP_MIN, value, 0, address); }

uint8_t  LDUMAX_B(uint8_t  value, uint8_t*  address) { return atomic_op<uint8_t,  uint8_t> (OP_MAX, value, 0, address); }
uint16_t LDUMAX_H(uint16_t value, uint16_t* address) { return atomic_op<uint16_t, uint16_t>(OP_MAX, value, 0, address); }
uint32_t LDUMAX_W(uint32_t value, uint32_t* address) { return atomic_op<uint32_t, uint32_t>(OP_MAX, value, 0, address); }
uint64_t LDUMAX_X(uint64_t value, uint64_t* address) { return atomic_op<uint64_t, uint64_t>(OP_MAX, value, 0, address); }

uint8_t  LDUMIN_B(uint8_t  value, uint8_t*  address) { return atomic_op<uint8_t,  uint8_t> (OP_MIN, value, 0, address); }
uint16_t LDUMIN_H(uint16_t value, uint16_t* address) { return atomic_op<uint16_t, uint16_t>(OP_MIN, value, 0, address); }
uint32_t LDUMIN_W(uint32_t value, uint32_t* address) { return atomic_op<uint32_t, uint32_t>(OP_MIN, value, 0, address); }
uint64_t LDUMIN_X(uint64_t value, uint64_t* address) { return atomic_op<uint64_t, uint64_t>(OP_MIN, value, 0, address); }

}