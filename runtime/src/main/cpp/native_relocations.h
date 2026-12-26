#pragma once

#include <cstddef>
#include <cstdint>

namespace hookit {
// ARM uses Elf32_Rel for ordinary imports; AArch64 normally uses Elf64_Rela.
// Iterate the actual declared entry type, not one ABI's assumed stride.
template <typename Entry, typename Contains, typename Visit>
bool visit_relocations(const Entry* table, size_t bytes, Contains contains, Visit visit) {
    constexpr size_t kMaxTableBytes = 64 * 1024 * 1024;
    const auto address = reinterpret_cast<uintptr_t>(table);
    if (!table || bytes < sizeof(Entry) || bytes > kMaxTableBytes ||
        bytes % sizeof(Entry) != 0 || address % alignof(Entry) != 0 ||
        bytes > UINTPTR_MAX - address || !contains(address, bytes)) return false;
    const size_t count = bytes / sizeof(Entry);
    for (size_t index = 0; index < count; ++index) visit(table[index]);
    return true;
}

// An import relocation must never make a code page writable, even for a
// malformed ELF whose r_offset points into an executable PT_LOAD mapping.
constexpr bool import_slot_is_data(bool readable, bool executable) {
    return readable && !executable;
}
}  // namespace hookit
