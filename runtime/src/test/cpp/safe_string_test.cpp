#include "safe_string.h"
#include "native_bounds.h"

#include <cstdlib>
#include <iostream>

namespace {
void expect(bool value, const char* message) {
    if (!value) { std::cerr << message << '\n'; std::exit(1); }
}
}  // namespace

int main() {
    expect(hookit::contains_range<uint64_t>(0x1000, 0x1000, 0x1ff8, 8), "complete final word fits mapped range");
    expect(!hookit::contains_range<uint64_t>(0x1000, 0x1000, 0x1ffc, 8), "word straddling a mapping is rejected");
    expect(!hookit::contains_range<uint64_t>(UINT64_MAX - 1, 4, UINT64_MAX - 1, 1), "wrapping load segments are rejected");
    expect(!hookit::contains_range<uint32_t>(UINT32_MAX - 1, 4, UINT32_MAX - 1, 1), "ARM32 ranges cannot wrap");
    expect(!hookit::contains_range<uint64_t>(0x1000, 0x1000, 0x2000, 1), "half-open end is not readable");
    expect(!hookit::contains_range<uint64_t>(0x1000, 0x1000, 0x1000, 0), "zero-length probes are rejected");
    uint64_t address64 = 0;
    uint32_t address32 = 0;
    expect(hookit::add_address<uint64_t>(0x1000, 0x20, address64) && address64 == 0x1020, "checked relocation addition");
    expect(!hookit::add_address<uint64_t>(UINT64_MAX, 1, address64), "64-bit relocation cannot wrap");
    expect(!hookit::add_address<uint32_t>(UINT32_MAX, 1, address32), "32-bit relocation cannot wrap");
    // Simulate a string that ends at the very last byte of a readable page.
    const std::string source = "/proc/self/maps";
    const uintptr_t start = 0x11000 - source.size() - 1;
    size_t calls = 0;
    const auto reader = [&](uintptr_t address, char* output, size_t size) -> long {
        ++calls;
        if (address < start || address + size > start + source.size() + 1) return -14; // EFAULT
        std::memcpy(output, source.c_str() + address - start, size);
        return static_cast<long>(size);
    };
    expect(hookit::read_c_string(start, 4096, reader) == source, "page-end terminator accepted");
    expect(!hookit::read_c_string(1, 4096, reader), "bad caller pointer rejected by transport");
    const size_t before_null = calls;
    expect(!hookit::read_c_string(0, 4096, reader), "null rejected");
    expect(!hookit::read_c_string(UINTPTR_MAX - 3, 4096, reader), "overflow rejected");
    expect(calls == before_null, "invalid pointer range does not call reader");
    size_t bytes = 0;
    expect(!hookit::read_c_string(0x20000, 4096, [&](uintptr_t, char* output, size_t size) {
        std::memset(output, 'x', size); bytes += size; return static_cast<long>(size);
    }), "unterminated strings rejected");
    expect(bytes == 4096, "string reads are bounded");
    expect(hookit::read_c_string(0x20000, 4096, [](uintptr_t, char* output, size_t) {
        std::memcpy(output, "ok", 3); return 3L;
    }) == "ok", "short read with a complete terminator accepted");
    expect(!hookit::read_c_string(0x20000, 4096, [](uintptr_t, char* output, size_t) {
        std::memcpy(output, "bad", 3); return 3L;
    }), "partial unreadable strings rejected");
    expect(!hookit::read_c_string(0x20000, 4096, [](uintptr_t, char*, size_t) {
        return -14L;
    }), "kernel EFAULT for PROT_NONE/unmapped input falls back without dereferencing it");

    for (const size_t capacity : {1u, 2u, 16u, 257u}) {
        const std::string exact(capacity - 1, 'x');
        std::string guarded(capacity + 2, '#');
        size_t requested = 0;
        const auto copy_reader = [&](uintptr_t address, char* output, size_t size) -> long {
            requested += size;
            const size_t offset = address - 0x20000;
            if (offset > exact.size() || size > exact.size() + 1 - offset) return -14;
            std::memcpy(output, exact.c_str() + offset, size);
            return static_cast<long>(size);
        };
        expect(hookit::copy_c_string(0x20000, capacity, guarded.data() + 1, copy_reader) ==
            static_cast<long>(exact.size()), "exact-capacity string including empty string accepted");
        expect(std::string(guarded.data() + 1) == exact, "exact-capacity copy has a NUL terminator");
        expect(guarded.front() == '#' && guarded.back() == '#', "copy stays inside output capacity");
        expect(requested == capacity, "copy includes the final terminator slot exactly once");
    }
    std::array<char, 5> guarded{'#', '#', '#', '#', '#'};
    size_t requested = 0;
    expect(hookit::copy_c_string(0x20000, 3, guarded.data() + 1,
        [&](uintptr_t, char* output, size_t size) -> long {
            std::memset(output, 'x', size); requested += size; return static_cast<long>(size);
        }) < 0, "unterminated copy is rejected at its capacity");
    expect(requested == 3 && guarded.front() == '#' && guarded.back() == '#',
        "failed copy remains bounded and preserves guard bytes");
    expect(hookit::copy_c_string(start, 3, guarded.data() + 1,
        [](uintptr_t, char*, size_t) -> long { return -14; }) < 0,
        "copy transport faults do not dereference caller pointers");
    return 0;
}
