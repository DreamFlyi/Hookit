#pragma once

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstring>
#include <limits>
#include <optional>
#include <string>

#include <cstdio>

namespace hookit {
// Read caller-owned strings through a fault-reporting transport. Never dereference
// a libc caller's pointer: the kernel must retain ownership of EFAULT handling.
template <typename Reader>
std::optional<std::string> read_c_string(uintptr_t address, size_t limit, Reader read) {
    if (address == 0 || limit == 0 || address > std::numeric_limits<uintptr_t>::max() - limit)
        return std::nullopt;
    std::string output;
    std::array<char, 256> block{};
    while (output.size() < limit) {
        const uintptr_t position = address + output.size();
        // 4 KiB is a boundary on both Android 4 KiB and 16 KiB page devices.
        const size_t count = std::min({block.size(), limit - output.size(),
            static_cast<size_t>(4096 - position % 4096)});
        const auto copied = read(position, block.data(), count);
        if (copied <= 0 || static_cast<size_t>(copied) > count) return std::nullopt;
        const auto length = static_cast<size_t>(copied);
        const auto end = static_cast<const char*>(std::memchr(block.data(), '\0', length));
        if (end != nullptr) {
            output.append(block.data(), static_cast<size_t>(end - block.data()));
            return output;
        }
        output.append(block.data(), length);
        if (length < count) return std::nullopt;
    }
    return std::nullopt;
}

// Allocation-free variant for hook paths. Copies at most [limit - 1] bytes plus a NUL terminator
// into caller storage and returns the string length, or a negative value on any fault.
template <typename Reader>
long copy_c_string(uintptr_t address, size_t limit, char* output, Reader read) {
    if (address == 0 || limit == 0 || output == nullptr ||
        address > std::numeric_limits<uintptr_t>::max() - limit) return -1;
    std::array<char, 256> block{};
    size_t size = 0;
    while (size < limit) {
        const uintptr_t position = address + size;
        // The final output slot must also be read: a string of exactly limit - 1
        // characters fits when its NUL is in that slot.
        const size_t count = std::min({block.size(), limit - size,
            static_cast<size_t>(4096 - position % 4096)});
        const auto copied = read(position, block.data(), count);
        if (copied <= 0 || static_cast<size_t>(copied) > count) return -1;
        const auto length = static_cast<size_t>(copied);
        const auto end = static_cast<const char*>(std::memchr(block.data(), '\0', length));
        const size_t take = end != nullptr ? static_cast<size_t>(end - block.data()) : length;
        if (take > 0) {
            std::memcpy(output + size, block.data(), take);
            size += take;
        }
        if (end != nullptr) {
            output[size] = '\0';
            return static_cast<long>(size);
        }
        if (length < count) return -1;
    }
    return -1;
}
}  // namespace hookit
