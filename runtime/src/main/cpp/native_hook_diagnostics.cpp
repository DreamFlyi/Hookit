#include "native_hook_probe.h"

#include <cstdio>
#include <atomic>
#include <jni.h>
#include <unistd.h>

namespace {
hookit::ProbeFunction volatile sample_entry = hookit::probe_sample;
hookit::NativeHookProbe probe(sample_entry);
std::atomic<int> probe_process{0};
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_nativeHookDiagnostics(JNIEnv* env, jobject, jboolean run_probe) {
    // A fork child must not reuse the parent probe or its framework state.
    if (run_probe == JNI_TRUE) {
        const int process = static_cast<int>(getpid());
        int expected = 0;
        probe_process.compare_exchange_strong(expected, process, std::memory_order_acq_rel);
        if (probe_process.load(std::memory_order_acquire) != process)
            return env->NewStringUTF("Native API self-test is unavailable after fork");
    }
    try {
    const auto api = hookit::framework_native_api();
    const auto result = run_probe ? probe.run(api) : hookit::ProbeResult{hookit::native_hook_status(api)};
    char text[256];
    if (result.framework_error != 0) {
        std::snprintf(text, sizeof(text), "Native API v%u · %s (%d)", api.version, result.detail, result.framework_error);
    } else if (api.version != 0) {
        std::snprintf(text, sizeof(text), "Native API v%u · %s", api.version, result.detail);
    } else {
        return env->NewStringUTF(result.detail);
    }
    return env->NewStringUTF(text);
    } catch (...) {
        return env->NewStringUTF("Native API self-test failed with a native exception");
    }
}
