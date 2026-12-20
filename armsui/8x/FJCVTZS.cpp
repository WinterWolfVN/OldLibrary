#include <cmath>
#include <cstdint>
#include <cstring>

extern "C" {

struct Result {
    int32_t integer_value;
    uint32_t zero_flag;
};

Result FJCVTZS(double input) {
    constexpr double two_power_32 = 4294967296.0;
    constexpr double two_power_84 = two_power_32 * two_power_32 * 1048576.0;

    if (!std::isfinite(input) || std::fabs(input) >= two_power_84) {
        return {0, 0};
    }

    double quotient = std::trunc(input / two_power_32);
    double remainder = input - quotient * two_power_32;

    int64_t truncated = static_cast<int64_t>(remainder);
    uint32_t low_bits = static_cast<uint32_t>(truncated);

    int32_t integer_value;
    std::memcpy(&integer_value, &low_bits, sizeof(integer_value));

    bool is_negative_zero = (input == 0.0) && std::signbit(input);
    uint32_t zero_flag = (!is_negative_zero && static_cast<double>(integer_value) == input) ? 1U : 0U;

    return {integer_value, zero_flag};
}

}