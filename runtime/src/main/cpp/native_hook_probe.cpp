#include "native_hook_probe.h"

namespace hookit {
namespace {
int replacement(int value) { return value + 100; }
}

// Preserve an actual instruction body in optimized Thumb and AArch64 builds.
[[gnu::noinline]] int probe_sample(int input) {
    volatile int value = input;
    value = value * 3;
    return value + 1;
}

const char* native_hook_status(const NativeAPIEntries& api) {
    if (api.version == 0) return "尚未收到框架 Native API";
    if (api.version != kNativeApiVersion) return "不支持此 Native API 版本";
    if (api.hook_func == nullptr) return "框架缺少 Hook 安装接口";
    if (api.unhook_func == nullptr) return "框架仅支持安装，缺少卸载接口";
    return "框架已提供安装和卸载接口";
}

ProbeResult NativeHookProbe::run(const NativeAPIEntries& api) {
    if (running_.test_and_set(std::memory_order_acquire)) return {"自检正在运行"};
    struct Release {
        std::atomic_flag& running;
        ~Release() { running.clear(std::memory_order_release); }
    } release{running_};
    if (needs_restart_) return {"上次自检未能恢复，请重启演示宿主"};
    if (api.version != kNativeApiVersion || !api.hook_func || !api.unhook_func) return {native_hook_status(api)};
    constexpr int input = 7;
    constexpr int expected = input * 3 + 1;
    if (sample_(input) != expected) return {"样本原函数返回值异常"};

    try {
        int error = hook_.install(replacement, api);
        if (error != 0) return {"安装失败", error};

        const char* detail = "通过：替换、原函数调用和卸载恢复均已验证";
        try {
            if (sample_(input) != replacement(input)) detail = "替换函数未生效";
            else if (!hook_.original()) detail = "框架未返回原函数";
            else if (hook_.original()(input) != expected) detail = "原函数返回值异常";
        } catch (...) {
            detail = "调用样本时发生异常";
        }

        // A failed verification still owns a successful installation.
        error = hook_.remove();
        if (error != 0 || sample_(input) != expected) {
            needs_restart_ = true;
            return {error != 0 ? "卸载失败，请重启演示宿主" : "卸载后未恢复，请重启演示宿主", error};
        }
        return {detail};
    } catch (...) {
        // A throwing installer or remover may already have changed the entry.
        needs_restart_ = true;
        return {"无法确认样本已恢复，请重启演示宿主"};
    }
}
}
