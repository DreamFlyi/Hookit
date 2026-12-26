#include "native_relocations.h"

#include <cstdlib>
#include <iostream>
#include <limits>
#include <vector>

namespace {
void expect(bool value, const char* message) {
    if (!value) { std::cerr << message << '\n'; std::exit(1); }
}
struct Rel32 { uint32_t r_offset, r_info; };
struct Rela64 { uint64_t r_offset, r_info; int64_t r_addend; };

template <typename Entry>
void check_table(const Entry (&entries)[3]) {
    const auto start = reinterpret_cast<uintptr_t>(entries);
    const auto owns = [&](uintptr_t address, size_t bytes) { return address == start && bytes == sizeof(entries); };
    std::vector<uint64_t> offsets;
    auto visit = [&](const Entry& entry) { offsets.push_back(entry.r_offset); };
    expect(hookit::visit_relocations(entries, sizeof(entries), owns, visit), "valid table accepted");
    expect(offsets == std::vector<uint64_t>({0x1000, 0x2000, 0x3000}), "each actual ABI entry is visited once");
    offsets.clear();
    for (size_t bytes : {size_t{0}, sizeof(Entry) - 1, sizeof(entries) - 1, size_t{64 * 1024 * 1024 + 1}})
        expect(!hookit::visit_relocations(entries, bytes, owns, visit), "partial or oversized table rejected");
    expect(!hookit::visit_relocations(static_cast<const Entry*>(nullptr), sizeof(entries), owns, visit), "null table rejected");
    expect(!hookit::visit_relocations(reinterpret_cast<const Entry*>(start + 1), sizeof(entries), owns, visit), "unaligned table rejected");
    expect(!hookit::visit_relocations(entries, sizeof(entries), [](uintptr_t, size_t) { return false; }, visit), "table outside its loaded module rejected");
    const auto limit = std::numeric_limits<uintptr_t>::max() & ~(static_cast<uintptr_t>(alignof(Entry)) - 1);
    expect(!hookit::visit_relocations(reinterpret_cast<const Entry*>(limit), sizeof(entries),
        [](uintptr_t, size_t) { return true; }, visit), "address overflow rejected before reading");
    expect(offsets.empty(), "invalid tables never dereference entries");
}
}

int main() {
    check_table<Rel32>({{0x1000, 0x107}, {0x2000, 0x207}, {0x3000, 0x307}});
    check_table<Rela64>({{0x1000, 0x100000401, -1}, {0x2000, 0x200000402, 0}, {0x3000, 0x300000401, 32}});
    expect(hookit::import_slot_is_data(true, false), "readable data import slot allowed");
    expect(!hookit::import_slot_is_data(true, true), "executable import target never patched");
    expect(!hookit::import_slot_is_data(false, false), "unreadable import target never patched");
    expect(!hookit::import_slot_is_data(false, true), "execute-only import target never patched");
}
