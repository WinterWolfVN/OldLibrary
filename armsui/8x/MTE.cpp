#include <cstdint>
#include <cstring>
#include <sys/mman.h>

namespace {

constexpr uint64_t address_space_mask = 0x0000FFFFFFFFFFFFULL;
constexpr uint64_t untagged_mask = 0x00FFFFFFFFFFFFFFULL;
constexpr uint64_t tag_field_mask = 0x0F00000000000000ULL;
constexpr unsigned tag_bit_shift = 56;

constexpr uint64_t root_bits = 16;
constexpr uint64_t middle_bits = 14;
constexpr uint64_t leaf_bits = 14;

constexpr uint64_t root_size = 1ULL << root_bits;
constexpr uint64_t middle_size = 1ULL << middle_bits;
constexpr uint64_t leaf_granules = 1ULL << leaf_bits;
constexpr uint64_t leaf_byte_size = leaf_granules / 2;

constexpr uint64_t middle_mask = middle_size - 1;
constexpr uint64_t leaf_mask = leaf_granules - 1;

struct ShadowLeafTable {
    uint8_t packed_tags[leaf_byte_size];
};

struct ShadowMiddleTable {
    ShadowLeafTable* entries[middle_size];
};

ShadowMiddleTable* shadow_root_table[root_size];

inline uint64_t strip_pointer_tag(uint64_t pointer) {
    return pointer & address_space_mask;
}

inline uint8_t extract_pointer_tag(uint64_t pointer) {
    return static_cast<uint8_t>((pointer >> tag_bit_shift) & 0x0FU);
}

inline uint64_t insert_pointer_tag(uint64_t pointer, uint8_t tag) {
    return (pointer & ~tag_field_mask) | (static_cast<uint64_t>(tag & 0x0FU) << tag_bit_shift);
}

inline void* allocate_zeroed_pages(size_t byte_size) {
    void* memory = mmap(nullptr, byte_size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (memory == MAP_FAILED) {
        return nullptr;
    }
    return memory;
}

inline ShadowLeafTable* find_leaf_table(uint64_t granule_index) {
    uint64_t root_index = (granule_index >> (middle_bits + leaf_bits)) & (root_size - 1);
    ShadowMiddleTable* middle = __atomic_load_n(&shadow_root_table[root_index], __ATOMIC_ACQUIRE);
    if (middle == nullptr) {
        return nullptr;
    }
    uint64_t middle_index = (granule_index >> leaf_bits) & middle_mask;
    return __atomic_load_n(&middle->entries[middle_index], __ATOMIC_ACQUIRE);
}

inline ShadowLeafTable* get_or_create_leaf_table(uint64_t granule_index) {
    uint64_t root_index = (granule_index >> (middle_bits + leaf_bits)) & (root_size - 1);
    ShadowMiddleTable* middle = __atomic_load_n(&shadow_root_table[root_index], __ATOMIC_ACQUIRE);
    if (middle == nullptr) {
        auto* allocated_middle = static_cast<ShadowMiddleTable*>(allocate_zeroed_pages(sizeof(ShadowMiddleTable)));
        if (allocated_middle == nullptr) {
            return nullptr;
        }
        ShadowMiddleTable* expected_middle = nullptr;
        if (!__atomic_compare_exchange_n(&shadow_root_table[root_index], &expected_middle, allocated_middle, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
            munmap(allocated_middle, sizeof(ShadowMiddleTable));
            middle = expected_middle;
        } else {
            middle = allocated_middle;
        }
    }

    uint64_t middle_index = (granule_index >> leaf_bits) & middle_mask;
    ShadowLeafTable* leaf = __atomic_load_n(&middle->entries[middle_index], __ATOMIC_ACQUIRE);
    if (leaf == nullptr) {
        auto* allocated_leaf = static_cast<ShadowLeafTable*>(allocate_zeroed_pages(sizeof(ShadowLeafTable)));
        if (allocated_leaf == nullptr) {
            return nullptr;
        }
        ShadowLeafTable* expected_leaf = nullptr;
        if (!__atomic_compare_exchange_n(&middle->entries[middle_index], &expected_leaf, allocated_leaf, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
            munmap(allocated_leaf, sizeof(ShadowLeafTable));
            leaf = expected_leaf;
        } else {
            leaf = allocated_leaf;
        }
    }
    return leaf;
}

inline uint8_t read_granule_tag(uint64_t granule_index) {
    ShadowLeafTable* leaf = find_leaf_table(granule_index);
    if (leaf == nullptr) {
        return 0;
    }
    uint64_t leaf_offset = granule_index & leaf_mask;
    uint8_t packed = __atomic_load_n(&leaf->packed_tags[leaf_offset >> 1], __ATOMIC_ACQUIRE);
    uint8_t shift = static_cast<uint8_t>((leaf_offset & 1ULL) * 4ULL);
    return static_cast<uint8_t>((packed >> shift) & 0x0FU);
}

inline void write_granule_tag(uint64_t granule_index, uint8_t tag) {
    ShadowLeafTable* leaf = get_or_create_leaf_table(granule_index);
    if (leaf == nullptr) {
        return;
    }
    uint64_t leaf_offset = granule_index & leaf_mask;
    uint8_t* target_byte = &leaf->packed_tags[leaf_offset >> 1];
    uint8_t shift = static_cast<uint8_t>((leaf_offset & 1ULL) * 4ULL);
    uint8_t keep_mask = static_cast<uint8_t>(0xF0U >> shift);
    uint8_t shifted_tag = static_cast<uint8_t>((tag & 0x0FU) << shift);

    uint8_t current = __atomic_load_n(target_byte, __ATOMIC_RELAXED);
    for (;;) {
        uint8_t updated = static_cast<uint8_t>((current & keep_mask) | shifted_tag);
        if (__atomic_compare_exchange_n(target_byte, &current, updated, true, __ATOMIC_RELEASE, __ATOMIC_RELAXED)) {
            break;
        }
    }
}

inline uint64_t next_random_bits() {
    thread_local uint64_t state = 0;
    if (state == 0) {
        uint64_t timer = 0;
        asm volatile("mrs %0, cntvct_el0" : "=r"(timer));
        state = timer ^ reinterpret_cast<uint64_t>(&state);
        if (state == 0) {
            state = 0x9E3779B97F4A7C15ULL;
        }
    }
    state ^= state >> 12;
    state ^= state << 25;
    state ^= state >> 27;
    return state * 0x2545F4914F6CDD1DULL;
}

}

extern "C" {

uint64_t IRG(uint64_t pointer, uint64_t exclude_mask) {
    uint32_t allowed_mask = static_cast<uint32_t>((~exclude_mask) & 0xFFFFU);
    uint8_t chosen_tag = 0;
    if (allowed_mask != 0U) {
        uint32_t available_count = static_cast<uint32_t>(__builtin_popcount(allowed_mask));
        uint32_t pick_index = static_cast<uint32_t>(next_random_bits() % available_count);
        for (uint32_t step = 0; step < pick_index; ++step) {
            allowed_mask &= (allowed_mask - 1U);
        }
        chosen_tag = static_cast<uint8_t>(__builtin_ctz(allowed_mask));
    }
    return insert_pointer_tag(pointer, chosen_tag);
}

uint64_t GMI(uint64_t pointer, uint64_t exclude_mask) {
    uint8_t tag = extract_pointer_tag(pointer);
    return exclude_mask | (1ULL << tag);
}

uint64_t ADDG(uint64_t pointer, uint64_t byte_offset, uint8_t tag_offset) {
    uint64_t upper_bits = pointer & ~untagged_mask;
    uint64_t lower_address = (pointer + byte_offset) & untagged_mask;
    uint8_t new_tag = static_cast<uint8_t>((extract_pointer_tag(pointer) + tag_offset) & 0x0FU);
    return insert_pointer_tag(upper_bits | lower_address, new_tag);
}

uint64_t SUBG(uint64_t pointer, uint64_t byte_offset, uint8_t tag_offset) {
    uint64_t upper_bits = pointer & ~untagged_mask;
    uint64_t lower_address = (pointer - byte_offset) & untagged_mask;
    uint8_t new_tag = static_cast<uint8_t>((extract_pointer_tag(pointer) - tag_offset) & 0x0FU);
    return insert_pointer_tag(upper_bits | lower_address, new_tag);
}

int64_t SUBP(uint64_t first_pointer, uint64_t second_pointer) {
    uint64_t difference = (first_pointer - second_pointer) & untagged_mask;
    return static_cast<int64_t>(difference << 8) >> 8;
}

uint64_t LDG(uint64_t pointer) {
    uint64_t granule_index = strip_pointer_tag(pointer) >> 4;
    uint8_t tag = read_granule_tag(granule_index);
    return insert_pointer_tag(pointer, tag);
}

void STG(uint64_t pointer) {
    uint64_t granule_index = strip_pointer_tag(pointer) >> 4;
    write_granule_tag(granule_index, extract_pointer_tag(pointer));
}

void ST2G(uint64_t pointer) {
    uint64_t granule_index = strip_pointer_tag(pointer) >> 4;
    uint8_t tag = extract_pointer_tag(pointer);
    write_granule_tag(granule_index, tag);
    write_granule_tag(granule_index + 1ULL, tag);
}

void STZG(uint64_t pointer) {
    uint64_t aligned_address = strip_pointer_tag(pointer) & ~15ULL;
    write_granule_tag(aligned_address >> 4, extract_pointer_tag(pointer));
    std::memset(reinterpret_cast<void*>(aligned_address), 0, 16);
}

void STZ2G(uint64_t pointer) {
    uint64_t aligned_address = strip_pointer_tag(pointer) & ~15ULL;
    uint64_t granule_index = aligned_address >> 4;
    uint8_t tag = extract_pointer_tag(pointer);
    write_granule_tag(granule_index, tag);
    write_granule_tag(granule_index + 1ULL, tag);
    std::memset(reinterpret_cast<void*>(aligned_address), 0, 32);
}

uint64_t LDGM(uint64_t base_pointer) {
    uint64_t granule_index = (strip_pointer_tag(base_pointer) & ~255ULL) >> 4;
    ShadowLeafTable* leaf = find_leaf_table(granule_index);
    if (leaf == nullptr) {
        return 0;
    }
    uint64_t byte_offset = (granule_index & leaf_mask) >> 1;
    uint64_t packed_result = 0;
    for (uint64_t index = 0; index < 8; ++index) {
        uint8_t byte_value = __atomic_load_n(&leaf->packed_tags[byte_offset + index], __ATOMIC_ACQUIRE);
        packed_result |= static_cast<uint64_t>(byte_value) << (index * 8);
    }
    return packed_result;
}

void STGM(uint64_t base_pointer, uint64_t packed_tags) {
    uint64_t granule_index = (strip_pointer_tag(base_pointer) & ~255ULL) >> 4;
    ShadowLeafTable* leaf = get_or_create_leaf_table(granule_index);
    if (leaf == nullptr) {
        return;
    }
    uint64_t byte_offset = (granule_index & leaf_mask) >> 1;
    for (uint64_t index = 0; index < 8; ++index) {
        uint8_t byte_value = static_cast<uint8_t>((packed_tags >> (index * 8)) & 0xFFU);
        __atomic_store_n(&leaf->packed_tags[byte_offset + index], byte_value, __ATOMIC_RELEASE);
    }
}

void STZGM(uint64_t tag_source, uint64_t base_pointer) {
    uint64_t aligned_address = strip_pointer_tag(base_pointer) & ~255ULL;
    uint64_t granule_index = aligned_address >> 4;
    ShadowLeafTable* leaf = get_or_create_leaf_table(granule_index);
    if (leaf != nullptr) {
        uint8_t tag = extract_pointer_tag(tag_source);
        uint8_t doubled_tag = static_cast<uint8_t>(tag | (tag << 4));
        uint64_t byte_offset = (granule_index & leaf_mask) >> 1;
        for (uint64_t index = 0; index < 8; ++index) {
            __atomic_store_n(&leaf->packed_tags[byte_offset + index], doubled_tag, __ATOMIC_RELEASE);
        }
    }
    std::memset(reinterpret_cast<void*>(aligned_address), 0, 256);
}

bool VALIDATE_TAG(uint64_t pointer, uint64_t byte_size) {
    if (byte_size == 0) {
        return true;
    }
    uint8_t expected_tag = extract_pointer_tag(pointer);
    uint64_t start_address = strip_pointer_tag(pointer);
    uint64_t start_granule = start_address >> 4;
    uint64_t end_granule = (start_address + byte_size - 1ULL) >> 4;
    for (uint64_t granule = start_granule; granule <= end_granule; ++granule) {
        if (read_granule_tag(granule) != expected_tag) {
            return false;
        }
    }
    return true;
}

void CHECK_TAG(uint64_t pointer, uint64_t byte_size) {
    if (!VALIDATE_TAG(pointer, byte_size)) {
        __builtin_trap();
    }
}

}