#pragma once

#include "native_api.h"

#include <cerrno>
#include <type_traits>

namespace hookit {
// A reversible hook on a function declared by the native component. The owner
// quiesces callers for installation/removal and keeps the handle until removal succeeds.
template <auto Target>
class NativeHook {
    using Function = decltype(Target);
    static_assert(std::is_function_v<std::remove_pointer_t<Function>>);
    static_assert(Target != nullptr);
public:
    NativeHook() = default;
    NativeHook(const NativeHook&) = delete;
    NativeHook& operator=(const NativeHook&) = delete;

    int install(Function replacement, const NativeAPIEntries& api = framework_native_api()) {
        if (unhook_) return -EALREADY;
        if (api.version != kNativeApiVersion || !api.hook_func || !api.unhook_func) return -ENOTSUP;
        if (!replacement || replacement == Target) return -EINVAL;
        void* backup = nullptr;
        const int result = api.hook_func(reinterpret_cast<void*>(Target), reinterpret_cast<void*>(replacement), &backup);
        if (result == 0) {
            original_ = reinterpret_cast<Function>(backup);
            unhook_ = api.unhook_func;
        }
        return result;
    }

    Function original() const { return original_; }

    int remove() {
        if (!unhook_) return 0;
        const int result = unhook_(reinterpret_cast<void*>(Target));
        if (result == 0) {
            unhook_ = nullptr;
            original_ = nullptr;
        }
        return result;
    }
private:
    Function original_ = nullptr;
    UnhookFunType unhook_ = nullptr;
};
}
