#pragma once

#include <atomic>
#include <cstdint>

namespace hookit {
// Notifications never wait for a refresh. Only a complete scan acknowledges the
// generation it saw at entry; a load arriving during that scan remains pending.
class NativeRefreshRequests {
public:
    void request() { requested_.fetch_add(1, std::memory_order_acq_rel); }
    uint64_t snapshot() const { return requested_.load(std::memory_order_acquire); }
    void complete(uint64_t generation, bool successful = true) {
        if (successful) completed_.store(generation, std::memory_order_release);
    }
    bool pending() const { return snapshot() != completed_.load(std::memory_order_acquire); }
private:
    std::atomic<uint64_t> requested_{0};
    std::atomic<uint64_t> completed_{0};
};
}  // namespace hookit
