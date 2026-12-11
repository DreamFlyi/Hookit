#pragma once

#include "native_bounds.h"

#include <algorithm>
#include <cstddef>
#include <unordered_map>
#include <vector>

namespace hookit {
// Bookkeeping only: no saved slot is dereferenced while checking module ownership.
template <typename UInt>
class LoadedModuleRanges {
    struct Range { UInt begin, end; };
    std::vector<Range> ranges_;
    bool valid_ = true;

public:
    void invalidate() noexcept { valid_ = false; }

    void add(UInt bias, UInt offset, UInt length) noexcept {
        if (!valid_ || length == 0) return;
        UInt begin = 0, end = 0;
        if (!add_address(bias, offset, begin) || !add_address(begin, length, end)) {
            invalidate();
            return;
        }
        try { ranges_.push_back({begin, end}); }
        catch (...) { invalidate(); }
    }

    // An interrupted, malformed, empty or allocation-failed snapshot proves nothing.
    size_t erase_unloaded(std::unordered_map<UInt, UInt>& slots, bool complete) noexcept {
        if (!complete || !valid_ || ranges_.empty() || slots.empty()) return 0;
        std::sort(ranges_.begin(), ranges_.end(), [](const Range& left, const Range& right) {
            return left.begin < right.begin;
        });
        size_t merged = 0;
        for (const auto& range : ranges_) {
            if (merged != 0 && range.begin <= ranges_[merged - 1].end)
                ranges_[merged - 1].end = std::max(ranges_[merged - 1].end, range.end);
            else ranges_[merged++] = range;
        }
        ranges_.resize(merged);
        size_t erased = 0;
        for (auto slot = slots.begin(); slot != slots.end();) {
            auto range = std::upper_bound(ranges_.begin(), ranges_.end(), slot->first,
                [](UInt address, const Range& candidate) { return address < candidate.begin; });
            bool live = false;
            if (range != ranges_.begin()) {
                --range;
                live = contains_range(range->begin, range->end - range->begin,
                    slot->first, static_cast<UInt>(sizeof(UInt)));
            }
            if (live) ++slot;
            else { slot = slots.erase(slot); ++erased; }
        }
        return erased;
    }
};
}  // namespace hookit
