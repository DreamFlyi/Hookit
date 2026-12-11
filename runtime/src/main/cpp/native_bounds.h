#pragma once

#include <cstdint>
#include <limits>
#include <type_traits>

namespace hookit {
// Validate the whole half-open range without allowing pointer arithmetic to wrap.
template <typename UInt>
constexpr bool contains_range(UInt begin, UInt length, UInt address, UInt size) noexcept {
    static_assert(std::is_unsigned<UInt>::value, "address arithmetic must be unsigned");
    return length != 0 && size != 0 && begin <= std::numeric_limits<UInt>::max() - length &&
        address >= begin && address - begin < length && size <= length - (address - begin);
}

template <typename UInt>
constexpr bool add_address(UInt base, UInt offset, UInt& output) noexcept {
    static_assert(std::is_unsigned<UInt>::value, "address arithmetic must be unsigned");
    if (offset > std::numeric_limits<UInt>::max() - base) return false;
    output = base + offset;
    return true;
}
}  // namespace hookit
