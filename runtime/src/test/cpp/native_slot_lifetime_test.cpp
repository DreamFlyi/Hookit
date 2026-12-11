#include "native_slot_lifetime.h"

#include <cstdint>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <new>
#include <unordered_map>

namespace {
bool fail_next_allocation = false;
}

[[gnu::noinline]] void* operator new(std::size_t size) {
    if (fail_next_allocation) {
        fail_next_allocation = false;
        throw std::bad_alloc();
    }
    if (void* value = std::malloc(size == 0 ? 1 : size)) return value;
    throw std::bad_alloc();
}
[[gnu::noinline]] void operator delete(void* value) noexcept { std::free(value); }
[[gnu::noinline]] void operator delete(void* value, std::size_t) noexcept { std::free(value); }

namespace {
void expect(bool value, const char* message) {
    if (!value) { std::cerr << message << '\n'; std::exit(1); }
}

template <typename UInt>
void run() {
    using Slots = std::unordered_map<UInt, UInt>;
    constexpr UInt live = 0x2000;
    constexpr UInt stale = 0x3000;
    Slots slots{{live, 17}, {stale, 29}};
    hookit::LoadedModuleRanges<UInt> partial;
    partial.add(0x1000, 0x1000, 0x100);
    expect(partial.erase_unloaded(slots, false) == 0 && slots.size() == 2,
        "interrupted linker iteration retains every original");
    expect(partial.erase_unloaded(slots, true) == 1 && slots.size() == 1 &&
        slots.at(live) == 17, "only an unloaded address is erased; active original is unchanged");
    expect(partial.erase_unloaded(slots, true) == 0, "repeated cleanup is idempotent");

    slots.emplace(stale, 29);
    hookit::LoadedModuleRanges<UInt> malformed;
    malformed.add(0, live, 0x100);
    malformed.add(std::numeric_limits<UInt>::max(), 1, 1);
    expect(malformed.erase_unloaded(slots, true) == 0 && slots.size() == 2,
        "overflowing biased segment invalidates the whole snapshot");
    hookit::LoadedModuleRanges<UInt> overflow_end;
    overflow_end.add(0, live, 0x100);
    overflow_end.add(0, std::numeric_limits<UInt>::max() - 1, 8);
    expect(overflow_end.erase_unloaded(slots, true) == 0 && slots.size() == 2,
        "overflowing segment extent invalidates the whole snapshot");
    hookit::LoadedModuleRanges<UInt> failed;
    failed.add(0, live, 0x100);
    failed.invalidate();
    expect(failed.erase_unloaded(slots, true) == 0 && slots.size() == 2,
        "a malformed callback retains every original");
    hookit::LoadedModuleRanges<UInt> allocation_failed;
    allocation_failed.add(0, live, 0x100);
    fail_next_allocation = true;
    allocation_failed.add(0, live + 0x200, 0x100);
    expect(!fail_next_allocation && allocation_failed.erase_unloaded(slots, true) == 0 &&
        slots.size() == 2, "snapshot allocation failure preserves all restoration records");
    hookit::LoadedModuleRanges<UInt> empty;
    empty.add(0, 0, 0);
    expect(empty.erase_unloaded(slots, true) == 0 && slots.size() == 2,
        "an empty snapshot cannot discard restoration records");

    constexpr UInt end = 0x2100;
    constexpr UInt word = sizeof(UInt);
    Slots boundaries{{live, 1}, {end - word, 2}, {end - word + 1, 3}, {end, 4}, {live - 1, 5}};
    hookit::LoadedModuleRanges<UInt> segments;
    // Collection is independent of PF_R and skipped-module policy: include every PT_LOAD.
    segments.add(0, live + 0x80, 0x80);
    segments.add(0, live, 0x40);
    segments.add(0, live + 0x30, 0x50);
    expect(segments.erase_unloaded(boundaries, true) == 3 && boundaries.size() == 2 &&
        boundaries.at(live) == 1 && boundaries.at(end - word) == 2,
        "unsorted overlapping and adjacent ranges retain only complete pointer words");
    Slots gaps{{0x2020, 7}, {0x2080, 8}, {0x20f0, 9}};
    hookit::LoadedModuleRanges<UInt> disjoint;
    disjoint.add(0, 0x2000, 0x40);
    disjoint.add(0, 0x20c0, 0x40);
    expect(disjoint.erase_unloaded(gaps, true) == 1 && gaps.count(0x2080) == 0,
        "actual gaps between live modules are not stretched over");

    Slots cycling;
    for (UInt cycle = 0; cycle < 4096; ++cycle) {
        const UInt address = 0x10000 + cycle * 0x100;
        cycling.emplace(address, cycle + 1);
        hookit::LoadedModuleRanges<UInt> current;
        current.add(0, address, 0x80);
        current.erase_unloaded(cycling, true);
        expect(cycling.size() == 1 && cycling.at(address) == cycle + 1,
            "repeated unloads at distinct addresses do not retain historical nodes");
    }
}
}  // namespace

int main() {
    run<uint32_t>();
    run<uint64_t>();
}
