#pragma once

#include <cstdint>

// LSPosed Native Hook ABI. The modern API discovers this entry through
// META-INF/xposed/native_init.list; no bundled inline-hook engine is needed.
// https://github.com/LSPosed/LSPosed/wiki/Native-Hook
using HookFunType = int (*)(void* function, void* replacement, void** backup);
using UnhookFunType = int (*)(void* function);
using NativeOnModuleLoaded = void (*)(const char* name, void* handle);
struct NativeAPIEntries {
    uint32_t version;
    HookFunType hook_func;
    UnhookFunType unhook_func;
};

extern "C" [[gnu::visibility("default")]] NativeOnModuleLoaded native_init(const NativeAPIEntries* entries);

namespace hookit {
constexpr uint32_t kNativeApiVersion = 2;
// A snapshot of the framework's v2 table. Version zero means no usable handshake yet.
NativeAPIEntries framework_native_api();
// The framework owns dlopen observation. The observer must not throw or wait for
// another loader callback; registering it never installs an inline hook here.
void set_native_module_observer(NativeOnModuleLoaded observer);
}
