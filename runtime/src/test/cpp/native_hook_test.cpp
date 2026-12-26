#include "native_hook_probe.h"

#include <chrono>
#include <cstdlib>
#include <functional>
#include <future>
#include <iostream>
#include <string_view>

namespace {
using hookit::ProbeFunction;
ProbeFunction volatile entry = hookit::probe_sample;
enum class Fault { none, install, replacement, no_backup, wrong_backup, unhook, restore, throw_install, throw_original, throw_unhook };
struct CallbackFailure {};
int throwing_original(int) { throw CallbackFailure{}; }
Fault fault = Fault::none;
int installs = 0;
int removals = 0;
std::function<void()> on_install;
int load_notifications = 0;
void* loaded_handle = nullptr;
const char* loaded_name = nullptr;
void observe_load(const char* name, void* handle) {
    ++load_notifications;
    loaded_name = name;
    loaded_handle = handle;
}

void expect(bool value, const char* message) {
    if (!value) { std::cerr << message << '\n'; std::exit(1); }
}

int install(void* target, void* replacement, void** backup) {
    expect(target == reinterpret_cast<void*>(hookit::probe_sample), "expected owned sample");
    ++installs;
    if (on_install) on_install();
    if (fault == Fault::install) return 17;
    if (fault != Fault::no_backup) *backup = fault == Fault::wrong_backup ? replacement : target;
    if (fault == Fault::throw_original) *backup = reinterpret_cast<void*>(throwing_original);
    if (fault != Fault::replacement) entry = reinterpret_cast<ProbeFunction>(replacement);
    if (fault == Fault::throw_install) throw CallbackFailure{};
    return 0;
}

int remove_hook(void* target) {
    expect(target == reinterpret_cast<void*>(hookit::probe_sample), "remove the installed target");
    ++removals;
    if (fault == Fault::unhook) return -23;
    if (fault != Fault::restore) entry = hookit::probe_sample;
    if (fault == Fault::throw_unhook) throw CallbackFailure{};
    return 0;
}
}

int main() {
    const NativeAPIEntries api{2, install, remove_hook};
    expect(native_init(nullptr) == nullptr, "a missing handshake cannot register a callback");
    expect(!hookit::framework_native_api().hook_func, "no framework initially");
    const NativeAPIEntries unknown{3, install, remove_hook};
    expect(native_init(&unknown) == nullptr, "an unknown ABI cannot register a callback");
    expect(hookit::framework_native_api().version == 3 && !hookit::framework_native_api().hook_func,
        "reject unknown table");
    NativeAPIEntries partial{2, install, nullptr};
    const auto notify = native_init(&partial);
    expect(notify != nullptr, "accepted handshake supplies native load notifications");
    hookit::set_native_module_observer(observe_load);
    const char name[] = "libfixture.so";
    int token = 0;
    notify(name, &token);
    expect(load_notifications == 1 && loaded_name == name && loaded_handle == &token,
        "native notification preserves the framework name and handle");
    hookit::set_native_module_observer(nullptr);
    notify(name, &token);
    expect(load_notifications == 1, "disabled hardening no longer observes loads");
    hookit::NativeHookProbe probe(entry);
    probe.run(hookit::framework_native_api());
    expect(installs == 0, "do not install a reversible hook without unhook");
    partial.hook_func = nullptr;
    expect(hookit::framework_native_api().hook_func == install, "copy the framework entries");
    const NativeAPIEntries other{2, +[](void*, void*, void**) { return -1; }, remove_hook};
    expect(native_init(&other) == nullptr, "a different provider cannot replace the notification bridge");
    expect(!hookit::framework_native_api().unhook_func, "do not mix hook providers");
    expect(native_init(&api) == notify, "the same provider retains the stable notification bridge");
    native_init(&partial);
    native_init(&unknown);
    expect(hookit::framework_native_api().unhook_func == remove_hook, "retain complete handshake");

    hookit::NativeHook<hookit::probe_sample> handle;
    expect(handle.install(nullptr) == -EINVAL, "reject null replacement");
    expect(handle.install(hookit::probe_sample) == -EINVAL, "reject recursive replacement");
    const auto replacement = +[](int value) { return value + 5; };
    expect(handle.install(replacement) == 0 && entry(7) == 12 && handle.original()(7) == 22,
        "typed install and backup");
    expect(handle.install(replacement) == -EALREADY, "reject a duplicate install");
    fault = Fault::unhook;
    expect(handle.remove() == -23 && handle.original() != nullptr, "retain handle after removal failure");
    fault = Fault::none;
    expect(handle.remove() == 0 && handle.original() == nullptr && entry(7) == 22, "retry removal");
    const int removed = removals;
    expect(handle.remove() == 0 && removals == removed, "idempotent removal");

    const std::string_view success = probe.run(api).detail;
    expect(success.find("通过") != std::string_view::npos && success == probe.run(api).detail, "repeatable probe");
    // Hold the first call inside its framework callback. Neither another thread
    // nor a callback on the owning thread should wait for it or modify the sample.
    using namespace std::chrono_literals;
    std::promise<void> entered, resume;
    auto resume_signal = resume.get_future();
    std::string_view nested_result;
    on_install = [&] {
        entered.set_value();
        resume_signal.wait();
        nested_result = probe.run(api).detail;
    };
    const int prior_installs = installs, prior_removals = removals;
    auto owner = std::async(std::launch::async, [&] { return probe.run(api); });
    expect(entered.get_future().wait_for(5s) == std::future_status::ready, "owner entered the installer");
    auto overlap = std::async(std::launch::async, [&] { return probe.run(api); });
    expect(overlap.wait_for(5s) == std::future_status::ready, "concurrent request must return while owner is paused");
    const std::string_view busy = overlap.get().detail;
    resume.set_value();
    expect(owner.wait_for(5s) == std::future_status::ready, "reentrant request must return to the installer");
    expect(busy == "自检正在运行" && nested_result == busy && owner.get().detail == success, "both busy callers reported");
    expect(installs == prior_installs + 1 && removals == prior_removals + 1, "only the owner modifies the sample");
    on_install = {};

    for (Fault failure : {Fault::replacement, Fault::no_backup, Fault::wrong_backup, Fault::throw_original}) {
        fault = failure;
        const int before = removals;
        expect(probe.run(api).detail != success && removals == before + 1 && entry(7) == 22,
            "failed verification must clean up");
    }
    fault = Fault::none;
    expect(probe.run(api).detail == success, "can retry after the sample is safely restored");
    fault = Fault::install;
    const int before = removals;
    expect(probe.run(api).framework_error == 17 && removals == before, "failed installation");
    for (Fault failure : {Fault::unhook, Fault::restore, Fault::throw_unhook, Fault::throw_install}) {
        hookit::NativeHookProbe damaged(entry);
        fault = failure;
        const auto result = damaged.run(api);
        expect(result.detail != success && result.framework_error == (failure == Fault::unhook ? -23 : 0),
            "failed restoration");
        // A subsequent check of the entry alone cannot establish whether the framework
        // still owns the modification. Model an entry that appears to work again.
        entry = hookit::probe_sample;
        fault = Fault::none;
        const int attempts = installs;
        expect(std::string_view(damaged.run(api).detail).find("重启") != std::string_view::npos, "report restart");
        expect(installs == attempts, "do not patch again after an uncertain installation or removal");
    }
}
