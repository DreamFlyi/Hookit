#pragma once

#include "native_hook.h"

#include <atomic>

namespace hookit {
using ProbeFunction = int (*)(int);
int probe_sample(int input);

struct ProbeResult {
    const char* detail;
    int framework_error = 0;
};

const char* native_hook_status(const NativeAPIEntries& api);

// Invoke the private sample indirectly so optimized builds execute its patched entry.
class NativeHookProbe {
public:
    explicit NativeHookProbe(ProbeFunction volatile& sample) : sample_(sample) {}
    ProbeResult run(const NativeAPIEntries& api);
private:
    ProbeFunction volatile& sample_;
    NativeHook<probe_sample> hook_;
    std::atomic_flag running_ = ATOMIC_FLAG_INIT;
    bool needs_restart_ = false;
};
}
