#include "native_api.h"

#include <atomic>

namespace {
std::atomic<uint32_t> observed_version{0};
std::atomic<HookFunType> install_hook{nullptr};
std::atomic<UnhookFunType> remove_hook{nullptr};
std::atomic<NativeOnModuleLoaded> module_observer{nullptr};

void module_loaded(const char* name, void* handle) {
    const auto observer = module_observer.load(std::memory_order_acquire);
    if (observer) observer(name, handle);
}
}

NativeAPIEntries hookit::framework_native_api() {
    // The hook provider is published first and never replaced. Read in reverse
    // order so an unhook always belongs to the returned hook, even during init.
    // Diagnostics can also read this snapshot after fork without inheriting a lock.
    const auto unhook = remove_hook.load();
    const auto hook = install_hook.load();
    return {hook ? kNativeApiVersion : observed_version.load(), hook, unhook};
}

void hookit::set_native_module_observer(NativeOnModuleLoaded observer) {
    module_observer.store(observer, std::memory_order_release);
}

extern "C" [[gnu::used]] NativeOnModuleLoaded native_init(const NativeAPIEntries* entries) {
    if (entries == nullptr) return nullptr;
    // Unknown ABI tables may not even contain the trailing function slots.
    observed_version.store(entries->version);
    if (entries->version != hookit::kNativeApiVersion || !entries->hook_func) return nullptr;
    // Keep the provider that owns existing hooks across duplicate handshakes.
    HookFunType owner = nullptr;
    if (!install_hook.compare_exchange_strong(owner, entries->hook_func) && owner != entries->hook_func)
        return nullptr;
    if (entries->unhook_func) {
        UnhookFunType empty = nullptr;
        remove_hook.compare_exchange_strong(empty, entries->unhook_func);
    }
    // Return a stable bridge even before hardening is selected. A later policy
    // can subscribe without another framework handshake or a Java Runtime hook.
    return module_loaded;
}
