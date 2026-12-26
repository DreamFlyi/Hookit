#include "native_policy.h"

#include <cstdlib>
#include <iostream>

namespace {
void expect(bool value, const char* message) {
    if (!value) { std::cerr << message << '\n'; std::exit(1); }
}
}  // namespace

int main() {
    static_assert(hookit::kMaxHiddenPackages >= 136 + 256,
        "native transport must hold the built-in catalog and every supported user addition");
    for (const char* name : {"com.example.app", "Hook.JiuWu.Xp", "com.example.123", "com.example._name"})
        expect(hookit::valid_package_name(name), "JNI validation accepts core package syntax");
    for (const char* name : {"", "example", ".com.example", "com..example", "com.example.",
            "1com.example", "com.example-app", "com/example/app", "com.example app"})
        expect(!hookit::valid_package_name(name), "JNI validation rejects malformed package components");
    expect(!hookit::valid_package_name(std::string("com.example\0.app", 16)), "embedded NUL package rejected");
    expect(!hookit::valid_package_name("com." + std::string(252, 'a')), "package size remains bounded");
    expect(hookit::normalize_buffer(nullptr, 0) == 0 && hookit::normalize_buffer(nullptr, 4096) == 0,
        "null normalization input is rejected without access");
    char empty_guard[1] = {'#'};
    expect(hookit::normalize_buffer(empty_guard, 0) == 0 && empty_guard[0] == '#',
        "empty normalization input does not write a root past capacity");
    char relative[] = "relative";
    expect(hookit::normalize_buffer(relative, 8) == 0 && std::string(relative) == "relative",
        "relative normalization input cannot grow past its caller buffer");
    hookit::NativePolicy policy{{"/system/xbin/su", "/data/adb/magisk"},
        "/data/app/module/base.apk", "/data/user/0/host/cache/hookit-native/libimgmap.so", {}};
    const auto normalized = hookit::normalize_absolute("/system//bin/../xbin/./su");
    expect(normalized && *normalized == "/system/xbin/su", "normalize absolute path");
    expect(!hookit::normalize_absolute("system/xbin/su"), "relative input is unresolved");
    expect(!hookit::normalize_absolute(std::string("/tmp/a\0b", 8)), "embedded NUL rejected");
    expect(!hookit::normalize_absolute(std::string(4096, '/')), "path length bounded");
    expect(hookit::hidden_path(*normalized, policy), "known probe hidden");
    expect(hookit::hidden_path("/data/adb/magisk/config", policy), "known directory child hidden");
    expect(!hookit::hidden_path("/data/adb/magisk-copy", policy), "sibling prefix preserved");
    expect(!hookit::hidden_path("/sdcard/music/su.mp3", policy), "ordinary filename preserved");

    expect(hookit::own_maps("/proc/self/maps", 123), "self maps");
    expect(hookit::own_maps("/proc/thread-self/maps", 123), "thread maps");
    expect(hookit::own_maps("/proc/123/maps", 123), "numeric own maps");
    expect(hookit::own_maps("/proc/123/task/456/maps", 123), "own process task");
    expect(hookit::own_maps("/proc/self/task/456/maps", 123), "self task alias");
    expect(!hookit::own_maps("/proc/456/maps", 123), "other process untouched");
    expect(!hookit::own_maps("/proc/123/task/x/maps", 123), "invalid task untouched");
    expect(!hookit::own_maps("/proc/self/smaps", 123), "own_maps only names the maps view");
    expect(!hookit::own_maps("/proc/self/maps/backup", 123), "maps sibling untouched");
    expect(hookit::own_proc("/proc/self/smaps", 123) == hookit::ProcKind::Smaps, "smaps view");
    expect(hookit::own_proc("/proc/123/smaps_rollup", 123) == hookit::ProcKind::Smaps, "rollup view");
    expect(hookit::own_proc("/proc/self/task/456/smaps", 123) == hookit::ProcKind::Smaps, "task smaps view");
    expect(hookit::own_proc("/proc/456/smaps", 123) == hookit::ProcKind::None, "other process smaps untouched");
    expect(hookit::own_proc("/proc/self/task/x/smaps", 123) == hookit::ProcKind::None, "invalid task smaps untouched");
    expect(hookit::own_proc("/proc/net/unix", 123) == hookit::ProcKind::NetUnix, "unix socket table view");
    expect(hookit::own_proc("/proc/self/net/unix", 123) == hookit::ProcKind::NetUnix, "self unix socket table view");

    expect(hookit::hidden_library(policy.module_apk, policy), "own APK mapping hidden");
    expect(hookit::hidden_library(policy.module_apk + "!/lib/arm64-v8a/libhookit.so", policy), "APK zip library hidden");
    expect(hookit::hidden_library(policy.own_library + " (deleted)", policy), "own deleted library hidden");
    expect(hookit::hidden_library("/system/lib64/liblsposed.so", policy), "known framework library hidden");
    expect(!hookit::hidden_library(policy.module_apk + ".backup", policy), "APK path prefix preserved");
    expect(!hookit::hidden_library("/data/app/host/lib/libmagisk-player.so", policy), "ordinary keyword library preserved");
    expect(hookit::hidden_library("/data/app/~~abc/org.lsposed.manager-xyz/base.apk", policy), "framework package mapping hidden");
    expect(hookit::hidden_library("/memfd:lspd.dex (deleted)", policy), "framework dex memfd hidden");
    expect(hookit::hidden_library("/data/adb/lspd/config.dex", policy), "framework data artifact hidden");
    expect(hookit::hidden_library("/data/app/host/lib/arm64/libfrida-agent-64.so", policy), "frida agent hidden");
    expect(!hookit::hidden_library("/sdcard/Documents/lsposed-guide.pdf", policy), "ordinary document preserved");
    expect(!hookit::hidden_library("/data/app/host/lib/libbusiness.so", policy), "ordinary library preserved");
    expect(hookit::hidden_probe("/data/adb/lspd/base.apk", policy), "probe target hidden");
    hookit::NativePolicy packages{{}, "", "", {"com.example.scene"}};
    for (const char* hidden : {"/data/data/com.example.scene", "/data/user/0/com.example.scene/files/x",
            "/data/user_de/0/com.example.scene", "/data/app/~~abc/com.example.scene-xyz/base.apk",
            "/data/app/com.example.scene-2/base.apk", "/storage/emulated/0/Android/data/com.example.scene",
            "/storage/emulated/0/Android/obb/com.example.scene", "/sdcard/Android/data/com.example.scene/cache",
            "/storage/self/primary/Android/data/com.example.scene"}) {
        expect(hookit::hidden_path(hidden, packages), "hidden package directory answers absent");
    }
    for (const char* visible : {"/data/data/com.example.sceneholder", "/data/app/~~abc/com.example.other-1/base.apk",
            "/storage/emulated/0/Android/data/com.example.other", "/data/data/com.example"}) {
        expect(!hookit::hidden_path(visible, packages), "sibling package stays visible");
    }
    expect(hookit::hidden_path("/sdcard/Android/data/com.example\xE2\x80\x8B.scene", packages) &&
        hookit::hidden_path("/sdcard/Android/data\xE2\x80\x8B/com.example.scene", packages) &&
        hookit::hidden_path("/data/data/com\xC2\xAD.example.scene", packages),
        "ignorable code points do not bypass package matching");
    expect(hookit::hidden_path("/data/data/com.example.scene", {}) == false, "no packages configured");
    expect(!hookit::hidden_probe("/data/app/host/base.apk", policy), "host probe target preserved");
    expect(!hookit::hidden_library("", policy), "main executable preserved");
    expect(hookit::runtime_reader("/apex/com.android.art/lib64/libart.so", policy), "ART retains full view");
    expect(hookit::runtime_reader("/data/app/host/lib/libc++_shared.so", policy), "bundled unwinder retains full view");
    expect(hookit::runtime_reader(policy.own_library, policy), "module retains full view");
    expect(hookit::runtime_reader("", policy), "unidentified observer retains full view");
    expect(hookit::runtime_reader("libbusiness.so", policy), "unresolved library path retains full view");
    expect(!hookit::runtime_reader("/data/app/host/lib/libbusiness.so", policy), "host observer can be filtered");

    const std::string normal = "10000000-10001000 r-xp 00000000 08:01 42 /system/lib64/libc.so\n";
    const std::string module = "20000000-20001000 r--p 00000000 08:01 43 /data/app/module/base.apk\n";
    const std::string hook = "7f0000000000-7f0000001000 r-xp 00000000 00:01 9 /system/lib64/liblsposed.so (deleted)\n";
    const std::string heap = "30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-heap]\n";
    const std::string malformed = "plain text /system/lib64/liblsposed.so\n";
    const std::string tail = "40000000-40001000 r--p 00000000 00:00 0 /data/host/config";
    const std::string anonymous_module = "20000000-20001000 r--p 00000000 00:00 0\n";
    const std::string anonymous_hook = "7f0000000000-7f0000001000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n";
    expect(hookit::filter_maps(normal + module + heap + hook + malformed + tail, policy) ==
        normal + anonymous_module + heap + anonymous_hook + malformed + tail,
        "retain every range and permissions; preserve normal, malformed, and unterminated rows");
    const std::string heapMain = "30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-main space]\n";
    const std::string heapThread = "30001000-30002000 rw-p 00000000 00:00 0 [anon:dalvik-main space (new thread allocation)]\n";
    const std::string heapLarge = "30002000-30003000 rw-p 00000000 00:00 0 [anon:dalvik-large object space]\n";
    const std::string heapData = "30003000-30004000 rw-p 00000000 00:00 0 /data/app/host/base.apk\n";
    expect(hookit::filter_maps(heapMain + heapThread + heapLarge + heapData, policy) ==
        "30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-heap]\n"
        "30001000-30002000 rw-p 00000000 00:00 0 [anon:dalvik-heap]\n"
        "30002000-30003000 rw-p 00000000 00:00 0 [anon:dalvik-heap]\n" + heapData,
        "ART space names collapse to one neutral heap label");
    expect(hookit::filter_maps(heapMain, policy) ==
        "30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-heap]\n", "heap relabel is stable under a second pass");
    const std::string smaps = "7f0000000000-7f0000001000 r-xp 00000000 08:01 42 /apex/com.android.runtime/lib64/bionic/libc.so\n"
        "Rss: 16 kB\nAnonymous: 4 kB\nShared_Dirty: 4 kB\nShared_Clean: 12 kB\nPrivate_Dirty: 4 kB\n"
        "70000000-70001000 r-xp 00000000 08:01 43 /data/app/host/lib/arm64/libhost.so\nAnonymous: 8 kB\nShared_Dirty: 8 kB\n" +
        heapMain + "Anonymous: 512 kB\n";
    expect(hookit::filter_proc(smaps, hookit::ProcKind::Smaps, policy) ==
        "7f0000000000-7f0000001000 r-xp 00000000 08:01 42 /apex/com.android.runtime/lib64/bionic/libc.so\n"
        "Rss: 16 kB\nAnonymous: 0 kB\nShared_Dirty: 0 kB\nShared_Clean: 12 kB\nPrivate_Dirty: 4 kB\n"
        "70000000-70001000 r-xp 00000000 08:01 43 /data/app/host/lib/arm64/libhost.so\nAnonymous: 8 kB\nShared_Dirty: 8 kB\n"
        "30000000-30001000 rw-p 00000000 00:00 0 [anon:dalvik-heap]\nAnonymous: 512 kB\n",
        "smaps hides anonymous and shared-dirty system code pages and leaves host and heap counters alone");
    expect(hookit::filter_maps(module + hook, policy) == anonymous_module + anonymous_hook,
        "an all-module view must not become an empty mapping table");
    expect(hookit::filter_maps(anonymous_module + anonymous_hook, policy) == anonymous_module + anonymous_hook,
        "anonymous output is stable under another filtering pass");
    expect(hookit::filter_maps("10001000-10002000 rw-s 0000000000001000 08:01 999 /data/app/module/base.apk", policy) ==
        "10001000-10002000 rw-s 0000000000000000 00:00 0", "remove all file identity without changing a shared range");
    const std::string after_gap = "20003000-20004000 rw-p 00000000 00:00 0 [anon:host]\n";
    expect(hookit::filter_maps(module + after_gap, policy) == anonymous_module + after_gap,
        "do not close or stretch over an actual unmapped gap");
    const std::string first = "70000000-70001000 r-xp 00000000 08:01 42 /system/lib64/liblsposed.so\n";
    const std::string trampoline = "70001000-70002000 r-xp 00000000 00:00 0\n";
    const std::string second = "70002000-70003000 r-xp 00002000 08:01 42 /system/lib64/liblsposed.so\n";
    const std::string trailing = "70003000-70004000 r-xp 00000000 00:00 0\n";
    const auto no_final_newline = hookit::filter_maps(first + trampoline + second + trailing.substr(0, trailing.size() - 1), policy);
    expect(!no_final_newline.empty() && no_final_newline.back() != '\n',
        "discarded bridge records do not retain stale newline flags for later records");
    const std::string merged = "70000000-70003000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n";
    expect(hookit::filter_maps(first + trampoline + second, policy) == merged,
        "an inline trampoline between two hidden fragments is folded into one JIT-labelled row");
    expect(hookit::filter_maps(first + trampoline + second + trailing, policy) ==
        merged + "70003000-70004000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n",
        "a trailing anonymous mapping keeps its own line under the JIT label");
    expect(hookit::filter_maps("71000000-71001000 rw-p 00000000 00:00 0\n71001000-71002000 r--p 00000000 00:00 0\n", policy) ==
        "71000000-71001000 rw-p 00000000 00:00 0\n71001000-71002000 r--p 00000000 00:00 0\n",
        "anonymous data rows stay unnamed");
    const std::string adjacent = "70001000-70002000 r-xp 00001000 08:01 42 /system/lib64/liblsposed.so\n";
    const std::string pair = "70000000-70002000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n";
    expect(hookit::filter_maps(first + adjacent, policy) == pair, "adjacent hidden rows merge");
    expect(hookit::filter_maps(first + adjacent, policy, false) ==
        "70000000-70001000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n"
        "70001000-70002000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n",
        "smaps keeps one header per stats block");
    const std::string gapped = "70002000-70003000 r-xp 00002000 08:01 42 /system/lib64/liblsposed.so\n";
    expect(hookit::filter_maps(first + gapped, policy) == std::string("70000000-70001000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n") +
        "70002000-70003000 r-xp 00000000 00:00 0 [anon:dalvik-jit-code-cache]\n", "real gaps stay open");
    expect(hookit::filter_maps(hookit::filter_maps(first + adjacent, policy), policy) == pair,
        "a second filtering pass is stable");
    const std::string sockets = "Num RefCount Protocol Flags Type St Inode Path\n"
        "0: 2 0 1000001 1 0 11235 @org.lsposed.lspd\n1: 2 0 1002 1 0 11236 /dev/socket/host\n";
    expect(hookit::filter_proc(sockets, hookit::ProcKind::NetUnix, policy) ==
        "Num RefCount Protocol Flags Type St Inode Path\n1: 2 0 1002 1 0 11236 /dev/socket/host\n",
        "unix socket records naming a framework are dropped");
    // The streaming view must give the same bytes no matter where read() splits the input.
    const std::string stream_input = first + trampoline + second + trailing + heapMain + smaps + sockets;
    for (size_t split : {size_t{1}, size_t{7}, size_t{64}, size_t{4096}, size_t{1000000}}) {
        for (auto kind : {hookit::ProcKind::Maps, hookit::ProcKind::Smaps}) {
            const auto expected = hookit::filter_proc(stream_input, kind, policy);
            hookit::ProcView view(kind, policy);
            std::string produced;
            std::string pending;
            for (size_t at = 0; at < stream_input.size(); at += split) {
                const auto chunk = std::string_view(stream_input).substr(at, split);
                size_t start = 0;
                while (start < chunk.size()) {
                    const auto end = chunk.find('\n', start);
                    if (end == std::string_view::npos) { pending.append(chunk.substr(start)); break; }
                    if (pending.empty()) view.push(chunk.substr(start, end - start), true, produced);
                    else { pending.append(chunk.substr(start, end - start)); view.push(pending, true, produced); pending.clear(); }
                    start = end + 1;
                }
            }
            if (!pending.empty()) { view.push(pending, false, produced); pending.clear(); }
            view.finish(produced);
            expect(produced == expected && view.changed(), "streaming filter matches the whole-buffer result at any split");
        }
    }
    for (const char* prefix : {
        "20001000-20000000 r-xp 0 00:00 0", "20000000-20000000 r-xp 0 00:00 0",
        "10000000000000000-20000000000000000 r-xp 0 00:00 0", "20000000-20001000 r-xpx 0 00:00 0",
        "20000000-20001000 r-xp +0 00:00 0", "20000000-20001000 r-xp 0 100000000:00 0",
        "20000000-20001000 r-xp 0 00:00 18446744073709551616"}) {
        const std::string row = std::string(prefix) + " /system/lib64/liblsposed.so\n";
        expect(hookit::filter_maps(row, policy) == row, "malformed or overflowing maps rows fail open");
    }
    const std::string embedded_nul = module.substr(0, module.size() - 1) + std::string(1, '\0') + "\n";
    expect(hookit::filter_maps(embedded_nul, policy) == embedded_nul, "do not parse embedded NUL as a truncated pathname");
    expect(hookit::filter_maps("", policy).empty(), "empty input");
    return 0;
}
