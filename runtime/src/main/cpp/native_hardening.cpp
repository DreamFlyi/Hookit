#include "native_api.h"
#include "native_policy.h"
#include "direct_syscall.h"
#include "safe_string.h"
#include "native_bounds.h"
#include "native_slot_lifetime.h"
#include "native_relocations.h"
#include "native_refresh_requests.h"

#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <link.h>
#include <linux/memfd.h>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <string_view>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <unordered_map>
#include <utility>
#include <vector>

namespace {
using hookit::NativePolicy;
using hookit::sys::pointer;
using hookit::sys::raw;
using hookit::sys::result;
std::atomic<int> enabled{0};
// A fork child inherits locks and the pipe descriptions but not their owning threads.
// Check this scalar before touching even atomic shared_ptr (which may use an internal lock).
std::atomic<int> configuration_process{0};
struct Configuration : NativePolicy {
    int channel[2] = {-1, -1};
    mutable std::mutex copy_mutex;

    long copy(uintptr_t source, char* destination, size_t count) const noexcept {
        try {
        std::lock_guard<std::mutex> lock(copy_mutex);
        long written;
        do { written = raw(SYS_write, channel[1], static_cast<long>(source), static_cast<long>(count)); }
        while (written == -EINTR);
        if (written > 0) {
            size_t received = 0;
            while (received < static_cast<size_t>(written)) {
                const long copied = raw(SYS_read, channel[0], pointer(destination + received), written - received);
                if (copied == -EINTR) continue;
                if (copied <= 0) break;
                received += static_cast<size_t>(copied);
            }
            if (received == static_cast<size_t>(written)) return written;
        }
        // A failed or interrupted copy must leave no bytes for the next caller.
        char discarded[256];
        long drained;
        do { drained = raw(SYS_read, channel[0], pointer(discarded), sizeof(discarded)); }
        while (drained > 0 || drained == -EINTR);
        return -EFAULT;
        } catch (...) { return -EFAULT; }
    }

    ~Configuration() {
        const int saved = errno;
        for (int fd : channel) if (fd >= 0) raw(SYS_close, fd);
        errno = saved;
    }
};
std::shared_ptr<const Configuration> current_policy;
std::mutex install_mutex;
hookit::NativeRefreshRequests load_requests;
thread_local bool installing_redirects = false;
struct InstallationScope {
    bool previous = installing_redirects;
    InstallationScope() { installing_redirects = true; }
    ~InstallationScope() { installing_redirects = previous; }
};
// Observable counters for the manager log: what the native layer redirected and rewrote.
struct HardeningStats {
    std::atomic<uint64_t> refreshes{0};
    std::atomic<uint64_t> modules{0};
    std::atomic<uint64_t> slots{0};
    std::atomic<uint64_t> rewrites{0};
    std::atomic<uint64_t> failures{0};
    std::atomic<uint64_t> views[4]{};
};
HardeningStats stats;
// Import slots redirected to the proxies below, keyed by slot address with their original value.
std::unordered_map<uintptr_t, uintptr_t> redirected_slots;
// Changes on every configuration so per-thread observer classifications do not outlive a policy.
std::atomic<uint64_t> policy_generation{0};
thread_local unsigned int hook_depth = 0;
thread_local bool client_bypass = false;
// dladdr() takes the linker lock; classify each return address once per thread and policy.
thread_local uint64_t observer_generation = 0;
thread_local uintptr_t observer_pc = 0;
thread_local bool observer_value = false;

int (*real_open)(const char*, int, ...) = nullptr;
int (*real_open64)(const char*, int, ...) = nullptr;
int (*real_openat)(int, const char*, int, ...) = nullptr;
int (*real_openat64)(int, const char*, int, ...) = nullptr;
int (*real_open_2)(const char*, int) = nullptr;
int (*real_openat_2)(int, const char*, int) = nullptr;
FILE* (*real_fopen)(const char*, const char*) = nullptr;
FILE* (*real_fopen64)(const char*, const char*) = nullptr;
int (*real_access)(const char*, int) = nullptr;
int (*real_faccessat)(int, const char*, int, int) = nullptr;
int (*real_stat)(const char*, void*) = nullptr;
int (*real_stat64)(const char*, void*) = nullptr;
int (*real_lstat)(const char*, void*) = nullptr;
int (*real_lstat64)(const char*, void*) = nullptr;
int (*real_fstatat)(int, const char*, void*, int) = nullptr;
int (*real_fstatat64)(int, const char*, void*, int) = nullptr;
using IterateCallback = int (*)(dl_phdr_info*, size_t, void*);
int (*real_iterate)(IterateCallback, void*) = nullptr;
struct dirent* (*real_readdir)(DIR*) = nullptr;
struct dirent64* (*real_readdir64)(DIR*) = nullptr;

bool eligible_observer(void* address, const NativePolicy& policy) noexcept {
    const auto pc = reinterpret_cast<uintptr_t>(address);
    const auto generation = policy_generation.load(std::memory_order_acquire);
    if (pc != 0 && pc == observer_pc && generation == observer_generation) return observer_value;
    const int saved_errno = errno;
    Dl_info info{};
    const bool result = pc != 0 && dladdr(address, &info) != 0 && info.dli_fname != nullptr &&
        !hookit::runtime_reader(info.dli_fname, policy);
    errno = saved_errno;
    observer_pc = pc;
    observer_generation = generation;
    observer_value = result;
    return result;
}

class Call {
public:
    explicit Call(void* caller) noexcept : saved_errno_(errno), caller_(caller) {
        if (hook_depth++ == 0 && !client_bypass &&
            configuration_process.load(std::memory_order_acquire) == raw(SYS_getpid)) {
            features = enabled.load(std::memory_order_acquire);
            if (features != 0) policy = std::atomic_load(&current_policy);
        }
        errno = saved_errno_;
    }
    ~Call() {
        const int result_errno = errno;
        policy.reset();
        --hook_depth;
        errno = result_errno;
    }
    Call(const Call&) = delete;
    Call& operator=(const Call&) = delete;

    // Hook paths stay allocation-free and non-throwing: libc callers may hold arbitrary locks.
    bool hidden(int directory, const char* path) const noexcept {
        if (!(features & hookit::kFiles) || !policy) return false;
        char resolved[hookit::kMaxPath];
        size_t length = 0;
        const bool hide = resolve(directory, path, resolved, &length) &&
            hookit::hidden_path(std::string_view(resolved, length), *policy);
        errno = hide ? ENOENT : saved_errno_;
        return hide;
    }

    int filtered(int fd, int directory, const char* path, int flags) const noexcept;
    bool maps(int directory, const char* path, hookit::ProcKind* kind) const noexcept {
        if (!(features & hookit::kMaps) || !policy) return false;
        *kind = hookit::ProcKind::None;
        char resolved[hookit::kMaxPath];
        size_t length = 0;
        if (!resolve(directory, path, resolved, &length)) return false;
        *kind = hookit::own_proc(std::string_view(resolved, length), static_cast<int>(raw(SYS_getpid)));
        if (*kind == hookit::ProcKind::None || !host_observer()) {
            *kind = hookit::ProcKind::None;
            return false;
        }
        return true;
    }
    int features = 0;
    std::shared_ptr<const Configuration> policy;
    bool host_observer() const noexcept { return policy && eligible_observer(caller_, *policy); }

private:
    int saved_errno_;
    void* caller_;
    // Resolves like the kernel: absolute paths are taken verbatim, relative paths against the
    // descriptor (or the working directory). Output storage is fixed-size; nothing may throw.
    bool resolve(int directory, const char* path, char* output, size_t* length) const noexcept {
        if (!policy || policy->channel[0] < 0) return false;
        const auto address = reinterpret_cast<uintptr_t>(path);
        const auto copied = hookit::copy_c_string(address, hookit::kMaxPath, output,
            [this](uintptr_t source, char* destination, size_t count) {
                return policy->copy(source, destination, count);
            });
        if (copied <= 0) return false;
        const size_t size = static_cast<size_t>(copied);
        if (output[0] == '/') {
            *length = hookit::normalize_buffer(output, size);
            return true;
        }
        char link[64];
        if (directory == AT_FDCWD) std::snprintf(link, sizeof(link), "/proc/self/cwd");
        else std::snprintf(link, sizeof(link), "/proc/self/fd/%d", directory);
        char base[hookit::kMaxPath];
        const auto linked = result(raw(SYS_readlinkat, AT_FDCWD, pointer(link), pointer(base), sizeof(base) - 1));
        if (linked <= 0) return false;
        const size_t prefix = static_cast<size_t>(linked);
        if (prefix + 1 + size >= hookit::kMaxPath) return false;
        std::memmove(output + prefix + 1, output, size + 1);
        std::memcpy(output, base, prefix);
        output[prefix] = '/';
        *length = hookit::normalize_buffer(output, prefix + 1 + size);
        return true;
    }
};

// Own the temporary descriptors even if allocating the bounded snapshot fails.
class Fd {
public:
    explicit Fd(int value) : value_(value) {}
    ~Fd() {
        const int saved = errno;
        if (value_ >= 0) raw(SYS_close, value_);
        errno = saved;
    }
    int get() const { return value_; }
    int release() { const int value = value_; value_ = -1; return value; }
    Fd(const Fd&) = delete;
    Fd& operator=(const Fd&) = delete;
private:
    int value_;
};

// Open an independent description. dup() would consume the caller's shared offset.
int reopen_readonly(int fd, int flags) {
    char path[64];
    std::snprintf(path, sizeof(path), "/proc/self/fd/%d", fd);
    return static_cast<int>(result(raw(SYS_openat, AT_FDCWD, pointer(path),
        O_RDONLY | (flags & (O_CLOEXEC | O_NONBLOCK | O_LARGEFILE)), 0)));
}

bool verified_proc(int fd, hookit::ProcKind* kind) {
    char link[64];
    std::snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
    char target[hookit::kMaxPath];
    const auto length = result(raw(SYS_readlinkat, AT_FDCWD, pointer(link), pointer(target), sizeof(target)));
    if (length <= 0 || static_cast<size_t>(length) >= sizeof(target)) return false;
    *kind = hookit::own_proc(std::string_view(target, static_cast<size_t>(length)), static_cast<int>(raw(SYS_getpid)));
    return *kind != hookit::ProcKind::None;
}

bool write_all(int fd, const std::string& text) {
    size_t written = 0;
    while (written < text.size()) {
        const auto count = result(raw(SYS_write, fd, pointer(text.data() + written), text.size() - written));
        if (count < 0) { if (errno == EINTR) continue; return false; }
        if (count == 0) return false;
        written += static_cast<size_t>(count);
    }
    return true;
}

int proc_snapshot(int source, int flags, const NativePolicy& policy, hookit::ProcKind kind) {
    hookit::ProcKind verified = hookit::ProcKind::None;
    if (!verified_proc(source, &verified) || verified != kind) return -1;
    Fd input(reopen_readonly(source, O_CLOEXEC));
    if (input.get() < 0) return -1;
    // Anonymous, sealed, read-only snapshot. No host-private file, read hook,
    // descriptor registry, offset emulation, or process-wide signal handler.
    Fd memory(static_cast<int>(result(raw(SYS_memfd_create, pointer("jit-metadata"), MFD_CLOEXEC | MFD_ALLOW_SEALING))));
    if (memory.get() < 0) return -1;
    // The file is filtered line by line straight into the snapshot, so its size never matters.
    // A whole-file buffer with a budget made the smaps view disappear intermittently in large
    // processes; this path has no budget to exceed.
    hookit::ProcView view(kind, policy);
    std::string out;
    std::string pending;
    char buffer[65536];
    while (true) {
        const auto count = result(raw(SYS_read, input.get(), pointer(buffer), sizeof(buffer)));
        if (count < 0 && errno == EINTR) continue;
        if (count < 0) { stats.failures.fetch_add(1, std::memory_order_relaxed); return -1; }
        if (count == 0) break;
        std::string_view chunk(buffer, static_cast<size_t>(count));
        size_t start = 0;
        while (start < chunk.size()) {
            const auto end = chunk.find('\n', start);
            if (end == std::string_view::npos) {
                pending.append(chunk.substr(start));
                break;
            }
            if (pending.empty()) view.push(chunk.substr(start, end - start), true, out);
            else {
                pending.append(chunk.substr(start, end - start));
                view.push(pending, true, out);
                pending.clear();
            }
            start = end + 1;
            if (out.size() >= 65536) {
                if (!write_all(memory.get(), out)) return -1;
                out.clear();
            }
        }
    }
    if (!pending.empty()) { view.push(pending, false, out); pending.clear(); }
    view.finish(out);
    if (!view.changed()) return -1;
    if (!out.empty() && !write_all(memory.get(), out)) return -1;
    stats.rewrites.fetch_add(1, std::memory_order_relaxed);
    stats.views[static_cast<size_t>(kind)].fetch_add(1, std::memory_order_relaxed);
#if defined(__LP64__)
    constexpr long fcntl_number = SYS_fcntl;
#else
    constexpr long fcntl_number = SYS_fcntl64;
#endif
    if (result(raw(fcntl_number, memory.get(), F_ADD_SEALS,
        F_SEAL_WRITE | F_SEAL_GROW | F_SEAL_SHRINK | F_SEAL_SEAL)) < 0) return -1;
    return reopen_readonly(memory.get(), flags);
}

int Call::filtered(int fd, int directory, const char* path, int flags) const noexcept {
    // O_PATH, writes, directory opens, and special open semantics retain the original FD.
    constexpr int supported = O_CLOEXEC | O_LARGEFILE | O_NOFOLLOW | O_NONBLOCK;
    if (fd < 0 || !(features & hookit::kMaps) || !policy || (flags & O_ACCMODE) != O_RDONLY ||
        (flags & ~supported) != 0) return fd;
    const int result_errno = errno;
    try {
        hookit::ProcKind kind = hookit::ProcKind::None;
        if (maps(directory, path, &kind)) {
            const int replacement = proc_snapshot(fd, flags, *policy, kind);
            if (replacement >= 0) {
                // No other thread has observed this newly opened descriptor yet.
                raw(SYS_close, fd);
                errno = result_errno;
                return replacement;
            }
        }
    } catch (...) { /* Resource pressure must leave the host's real stream usable. */ }
    errno = result_errno;
    return fd;
}

bool needs_mode(int flags) {
    return (flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE;
}

#define OPEN_PROXY(name) \
int proxy_##name(const char* path, int flags, ...) { \
    mode_t mode = 0; \
    if (needs_mode(flags)) { va_list args; va_start(args, flags); mode = va_arg(args, int); va_end(args); } \
    Call call(__builtin_extract_return_addr(__builtin_return_address(0))); \
    if (call.hidden(AT_FDCWD, path)) return -1; \
    const int fd = needs_mode(flags) ? real_##name(path, flags, mode) : real_##name(path, flags); \
    return call.filtered(fd, AT_FDCWD, path, flags); \
}
OPEN_PROXY(open)
OPEN_PROXY(open64)
#undef OPEN_PROXY

#define OPENAT_PROXY(name) \
int proxy_##name(int directory, const char* path, int flags, ...) { \
    mode_t mode = 0; \
    if (needs_mode(flags)) { va_list args; va_start(args, flags); mode = va_arg(args, int); va_end(args); } \
    Call call(__builtin_extract_return_addr(__builtin_return_address(0))); \
    if (call.hidden(directory, path)) return -1; \
    const int fd = needs_mode(flags) ? real_##name(directory, path, flags, mode) : real_##name(directory, path, flags); \
    return call.filtered(fd, directory, path, flags); \
}
OPENAT_PROXY(openat)
OPENAT_PROXY(openat64)
#undef OPENAT_PROXY

int proxy_open_2(const char* path, int flags) {
    Call call(__builtin_extract_return_addr(__builtin_return_address(0)));
    if (call.hidden(AT_FDCWD, path)) return -1;
    return call.filtered(real_open_2(path, flags), AT_FDCWD, path, flags);
}

int proxy_openat_2(int directory, const char* path, int flags) {
    Call call(__builtin_extract_return_addr(__builtin_return_address(0)));
    if (call.hidden(directory, path)) return -1;
    return call.filtered(real_openat_2(directory, path, flags), directory, path, flags);
}

// FILE owns its descriptor: filter a separate descriptor and close the original
// stream only after fdopen succeeds. No dangling FILE or descriptor reuse window.
FILE* open_stream(Call& call, FILE* stream, const char* path, const char* mode) {
    if (stream == nullptr || mode == nullptr || mode[0] != 'r') return stream;
    for (const char* part = mode + 1; *part != '\0'; ++part)
        if (*part != 'b' && *part != 'e') return stream;
    const int saved_errno = errno;
    const int flags = O_RDONLY | (std::strchr(mode, 'e') != nullptr ? O_CLOEXEC : 0);
    hookit::ProcKind kind = hookit::ProcKind::None;
    if (!call.maps(AT_FDCWD, path, &kind)) { errno = saved_errno; return stream; }
    Fd independent(reopen_readonly(fileno(stream), flags));
    if (independent.get() < 0) { errno = saved_errno; return stream; }
    const int source = independent.release();
    Fd result(call.filtered(source, AT_FDCWD, path, flags));
    if (result.get() == source) { errno = saved_errno; return stream; }
    FILE* replacement = fdopen(result.get(), mode);
    if (replacement == nullptr) { errno = saved_errno; return stream; }
    result.release();
    fclose(stream);
    errno = saved_errno;
    return replacement;
}

// Directory enumeration is filtered for every directory: entries of /proc/<pid>/d are judged by
// the target they point at, all other entries by their full path. Hidden entries never reach the
// caller, which covers Java File.listFiles(), native readdir and anything built on them.
bool directory_path(DIR* dir, char* output, size_t capacity) noexcept {
    thread_local DIR* cached_directory = nullptr;
    thread_local int cached_descriptor = -1;
    thread_local size_t cached_length = 0;
    thread_local char cached[hookit::kMaxPath];
    if (dir == nullptr) return false;
    const int descriptor = dirfd(dir);
    if (dir != cached_directory || descriptor != cached_descriptor) {
        char link[64];
        std::snprintf(link, sizeof(link), "/proc/self/fd/%d", descriptor);
        const auto length = result(raw(SYS_readlinkat, AT_FDCWD, pointer(link), pointer(cached), sizeof(cached) - 1));
        if (length <= 0) return false;
        cached[length] = '\0';
        cached_directory = dir;
        cached_descriptor = descriptor;
        cached_length = static_cast<size_t>(length);
    }
    if (cached_length + 1 > capacity) return false;
    std::memcpy(output, cached, cached_length + 1);
    return true;
}

bool proc_fd_directory(std::string_view path) noexcept {
    if (path == "/proc/self/fd" || path == "/proc/thread-self/fd") return true;
    if (path.size() < 6 || path.compare(0, 6, "/proc/") != 0) return false;
    const auto rest = path.substr(6);
    const auto slash = rest.find('/');
    return slash != std::string_view::npos && rest.substr(slash + 1) == "fd" &&
        !rest.substr(0, slash).empty() &&
        rest.substr(0, slash).find_first_not_of("0123456789") == std::string_view::npos;
}

bool hidden_fd_entry(const char* name, const NativePolicy& policy) noexcept {
    if (name == nullptr || name[0] == '\0') return false;
    for (const char* c = name; *c != '\0'; ++c) if (*c < '0' || *c > '9') return false;
    char link[64], target[hookit::kMaxPath];
    std::snprintf(link, sizeof(link), "/proc/self/fd/%s", name);
    const auto length = result(raw(SYS_readlinkat, AT_FDCWD, pointer(link), pointer(target), sizeof(target) - 1));
    if (length <= 0) return false;
    try { return hookit::hidden_probe(std::string_view(target, static_cast<size_t>(length)), policy); }
    catch (...) { return false; } // Allocation failure must not terminate a libc caller.
}

bool hidden_entry(DIR* dir, const char* name, const NativePolicy& policy) noexcept {
    char path[hookit::kMaxPath];
    if (!directory_path(dir, path, sizeof(path))) return false;
    const size_t length = std::strlen(path);
    const std::string_view directory(path, length);
    if (proc_fd_directory(directory)) return hidden_fd_entry(name, policy);
    const size_t name_length = std::strlen(name);
    if (length + 1 + name_length + 1 > sizeof(path)) return false;
    path[length] = '/';
    std::memcpy(path + length + 1, name, name_length + 1);
    return hookit::hidden_path(std::string_view(path, length + 1 + name_length), policy);
}

struct dirent* proxy_readdir(DIR* dir) {
    Call call(__builtin_extract_return_addr(__builtin_return_address(0)));
    for (;;) {
        struct dirent* entry = real_readdir(dir);
        if (entry == nullptr || !(call.features & hookit::kFiles) || !call.policy) return entry;
        const int result_errno = errno;
        const bool hide = hidden_entry(dir, entry->d_name, *call.policy);
        errno = result_errno;
        if (!hide) return entry;
    }
}

struct dirent64* proxy_readdir64(DIR* dir) {
    Call call(__builtin_extract_return_addr(__builtin_return_address(0)));
    for (;;) {
        struct dirent64* entry = real_readdir64(dir);
        if (entry == nullptr || !(call.features & hookit::kFiles) || !call.policy) return entry;
        const int result_errno = errno;
        const bool hide = hidden_entry(dir, entry->d_name, *call.policy);
        errno = result_errno;
        if (!hide) return entry;
    }
}

#define FOPEN_PROXY(name) \
FILE* proxy_##name(const char* path, const char* mode) { \
    Call call(__builtin_extract_return_addr(__builtin_return_address(0))); \
    if (call.hidden(AT_FDCWD, path)) return nullptr; \
    return open_stream(call, real_##name(path, mode), path, mode); \
}
FOPEN_PROXY(fopen)
FOPEN_PROXY(fopen64)
#undef FOPEN_PROXY

int proxy_access(const char* path, int mode) {
    Call call(__builtin_extract_return_addr(__builtin_return_address(0)));
    return call.hidden(AT_FDCWD, path) ? -1 : real_access(path, mode);
}


#define FSTATAT_PROXY(name) \
int proxy_##name(int directory, const char* path, void* output, int flags) { \
    Call call(__builtin_extract_return_addr(__builtin_return_address(0))); \
    return call.hidden(directory, path) ? -1 : real_##name(directory, path, output, flags); \
}
FSTATAT_PROXY(fstatat)
FSTATAT_PROXY(fstatat64)
#undef FSTATAT_PROXY

int proxy_faccessat(int directory, const char* path, int mode, int flags) {
    Call call(__builtin_extract_return_addr(__builtin_return_address(0)));
    return call.hidden(directory, path) ? -1 : real_faccessat(directory, path, mode, flags);
}

#define STAT_PROXY(name) \
int proxy_##name(const char* path, void* output) { \
    Call call(__builtin_extract_return_addr(__builtin_return_address(0))); \
    return call.hidden(AT_FDCWD, path) ? -1 : real_##name(path, output); \
}
STAT_PROXY(stat)
STAT_PROXY(stat64)
STAT_PROXY(lstat)
STAT_PROXY(lstat64)
#undef STAT_PROXY


struct Enumeration {
    IterateCallback callback;
    void* data;
    const NativePolicy* policy;
    size_t hidden = 0;
};

int library_callback(dl_phdr_info* info, size_t size, void* opaque) {
    const auto& enumeration = *static_cast<Enumeration*>(opaque);
    constexpr size_t name_end = offsetof(dl_phdr_info, dlpi_name) + sizeof(info->dlpi_name);
    if (info != nullptr && size >= name_end && info->dlpi_name != nullptr) {
        try { if (hookit::hidden_library(info->dlpi_name, *enumeration.policy)) return 0; }
        catch (...) { return enumeration.callback(info, size, enumeration.data); }
    }
    // The linker's load/unload counters must agree with the number of entries an observer sees;
    // an unexplained gap is itself a detection signal. Present the counters net of hidden entries.
    dl_phdr_info view{};
    if (info != nullptr) {
        std::memcpy(&view, info, std::min(size, sizeof(view)));
        const auto hidden = static_cast<unsigned long long>(enumeration.hidden);
        view.dlpi_adds = view.dlpi_adds > hidden ? view.dlpi_adds - hidden : 0;
    }
    // Let other enabled probes work inside the host's callback too.
    struct CallbackScope {
        unsigned int previous = hook_depth;
        CallbackScope() { hook_depth = 0; }
        ~CallbackScope() { hook_depth = previous; }
    } scope;
    return enumeration.callback(info != nullptr ? &view : nullptr, std::min(size, sizeof(view)), enumeration.data);
}

int proxy_iterate(IterateCallback callback, void* data) {
    Call call(__builtin_extract_return_addr(__builtin_return_address(0)));
    if (!(call.features & hookit::kLibraries) || !call.host_observer() || callback == nullptr ||
        !eligible_observer(reinterpret_cast<void*>(callback), *call.policy))
        return real_iterate(callback, data);
    struct Counter { const NativePolicy* policy; size_t hidden = 0; bool failed = false; } counter{call.policy.get(), 0, false};
    real_iterate([](dl_phdr_info* info, size_t size, void* opaque) -> int {
        auto& counter = *static_cast<Counter*>(opaque);
        if (info != nullptr && size >= offsetof(dl_phdr_info, dlpi_name) + sizeof(info->dlpi_name) && info->dlpi_name != nullptr) {
            try { if (hookit::hidden_library(info->dlpi_name, *counter.policy)) ++counter.hidden; }
            catch (...) { counter.failed = true; }
        }
        return 0;
    }, &counter);
    if (counter.failed) return real_iterate(callback, data);
    Enumeration enumeration{callback, data, call.policy.get(), counter.hidden};
    return real_iterate(library_callback, &enumeration);
}

// ---------------------------------------------------------------------------
// GOT/PLT redirection. libc keeps its original bytes: integrity checks on function
// entries and on libc's text stay clean, and no hook engine is needed. Only the import
// slots of loaded modules are pointed at the proxies above. libc itself, the linker and
// this module are left alone; internal libc calls never route through these slots.
// ---------------------------------------------------------------------------
struct Redirect {
    const char* name;
    void* proxy;
    void** real;
};

#define REDIRECT(name) { #name, reinterpret_cast<void*>(proxy_##name), reinterpret_cast<void**>(&real_##name) }
const Redirect kRedirects[] = {
    REDIRECT(open), REDIRECT(open64), REDIRECT(openat), REDIRECT(openat64),
    {"__open_2", reinterpret_cast<void*>(proxy_open_2), reinterpret_cast<void**>(&real_open_2)},
    {"__openat_2", reinterpret_cast<void*>(proxy_openat_2), reinterpret_cast<void**>(&real_openat_2)},
    REDIRECT(fopen), REDIRECT(fopen64),
    REDIRECT(access), REDIRECT(faccessat),
    REDIRECT(stat), REDIRECT(stat64), REDIRECT(lstat), REDIRECT(lstat64), REDIRECT(fstatat), REDIRECT(fstatat64),
    REDIRECT(readdir), REDIRECT(readdir64),
    {"dl_iterate_phdr", reinterpret_cast<void*>(proxy_iterate), reinterpret_cast<void**>(&real_iterate)},
};
#undef REDIRECT

#if defined(__LP64__)
constexpr auto kRelocationJumpSlot = R_AARCH64_JUMP_SLOT;
constexpr auto kRelocationGlobDat = R_AARCH64_GLOB_DAT;
#define HOOKIT_R_SYM(info) ELF64_R_SYM(info)
#define HOOKIT_R_TYPE(info) ELF64_R_TYPE(info)
#else
constexpr auto kRelocationJumpSlot = R_ARM_JUMP_SLOT;
constexpr auto kRelocationGlobDat = R_ARM_GLOB_DAT;
#define HOOKIT_R_SYM(info) ELF32_R_SYM(info)
#define HOOKIT_R_TYPE(info) ELF32_R_TYPE(info)
#endif

struct ModuleView {
    uintptr_t bias = 0;
    const ElfW(Phdr)* phdr = nullptr;
    ElfW(Half) phnum = 0;

    bool contains(uintptr_t address, size_t size = 1) const {
        for (ElfW(Half) index = 0; phdr != nullptr && index < phnum; ++index) {
            if (phdr[index].p_type != PT_LOAD || (phdr[index].p_flags & PF_R) == 0) continue;
            uintptr_t start = 0;
            if (hookit::add_address(bias, static_cast<uintptr_t>(phdr[index].p_vaddr), start) &&
                hookit::contains_range(start, static_cast<uintptr_t>(phdr[index].p_memsz), address,
                    static_cast<uintptr_t>(size))) return true;
        }
        return false;
    }
    // Dynamic entries hold link-time addresses; accept the biased or the raw value, but only
    // when it lands inside this module's load ranges.
    uintptr_t relocated(ElfW(Addr) value) const {
        if (value == 0) return 0;
        uintptr_t address = 0;
        if (hookit::add_address(bias, static_cast<uintptr_t>(value), address) && contains(address)) return address;
        return contains(static_cast<uintptr_t>(value)) ? static_cast<uintptr_t>(value) : 0;
    }
};

bool skipped_module(const char* name, const NativePolicy& policy) {
    if (name == nullptr || name[0] == '\0') return true;  // main executable and the linker's own entry
    const std::string_view view(name);
    if (view.front() == '[') return true;  // [vdso] and friends carry no imports
    const auto slash = view.find_last_of('/');
    const auto base = slash == std::string_view::npos ? view : view.substr(slash + 1);
    // libc, the linkers and this module keep their real imports: the proxies call the real
    // functions through these pointers, so a loop through their own slots would recurse.
    if (base == "libc.so" || base == "linker64" || base == "linker" || base == "ld-android.so" || base == "ld.so" ||
        base == "app_process64" || base == "app_process32" ||
        base.find("libhookit") != std::string_view::npos || base.find("libimgmap") != std::string_view::npos) return true;
    if (!policy.module_apk.empty() && view == policy.module_apk) return true;
    return false;
}

struct MappingProtection { uintptr_t begin, end; int protection; };

int mapping_protection(uintptr_t slot, const std::vector<MappingProtection>& mappings) {
    for (const auto& range : mappings) {
        if (range.end > range.begin && hookit::contains_range(range.begin, range.end - range.begin,
                slot, static_cast<uintptr_t>(sizeof(void*)))) return range.protection;
    }
    return 0;
}

bool write_slot(uintptr_t slot, void* value, const std::vector<MappingProtection>& mappings) {
    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) return false;
    const uintptr_t page = slot & ~(static_cast<uintptr_t>(page_size) - 1);
    const int protection = mapping_protection(slot, mappings);
    if (!hookit::import_slot_is_data((protection & PROT_READ) != 0, (protection & PROT_EXEC) != 0)) return false;
    void** entry = reinterpret_cast<void**>(slot);
    if (__atomic_load_n(entry, __ATOMIC_ACQUIRE) == value) return true;
    const bool changed = !(protection & PROT_WRITE);
    if (changed && result(raw(SYS_mprotect, page, static_cast<unsigned long>(page_size), protection | PROT_WRITE)) < 0) return false;
    struct RestoreProtection {
        uintptr_t page;
        long size;
        int protection;
        bool changed;
        bool restore() {
            if (!changed) return true;
            const int saved = errno;
            const bool restored = raw(SYS_mprotect, page, static_cast<unsigned long>(size), protection) >= 0;
            if (restored) changed = false;
            else {
                // Keep this exceptional state visible instead of treating a
                // still-writable RELRO page as a successfully refreshed slot.
                enabled.store(0, std::memory_order_release);
                stats.failures.fetch_add(1, std::memory_order_relaxed);
            }
            errno = saved;
            return restored;
        }
        ~RestoreProtection() { restore(); }
    } restore{page, page_size, protection, changed};
    void* previous = __atomic_load_n(entry, __ATOMIC_ACQUIRE);
    if (previous != value) {
        const auto saved = redirected_slots.find(slot);
        if (saved == redirected_slots.end()) {
            redirected_slots.emplace(slot, reinterpret_cast<uintptr_t>(previous));
            stats.slots.fetch_add(1, std::memory_order_relaxed);
        } else {
            // A dlclosed module can be replaced at the same address before the next refresh.
            // Retain the live slot's value, rather than a pointer into the previous module.
            saved->second = reinterpret_cast<uintptr_t>(previous);
        }
        __atomic_store_n(entry, value, __ATOMIC_RELEASE);
    }
    return restore.restore();
}

bool read_mapping_protections(std::vector<MappingProtection>& ranges) {
    long opened;
    do { opened = raw(SYS_openat, AT_FDCWD, pointer("/proc/self/maps"), O_RDONLY | O_CLOEXEC); }
    while (opened == -EINTR);
    if (opened < 0) return false;
    Fd file(static_cast<int>(opened));
    std::string text;
    char buffer[16384];
    bool complete = false;
    while (text.size() <= hookit::kMaxMaps) {
        const long count = result(raw(SYS_read, file.get(), pointer(buffer), sizeof(buffer)));
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) { complete = count == 0; break; }
        if (static_cast<size_t>(count) > hookit::kMaxMaps - text.size()) return false;
        text.append(buffer, static_cast<size_t>(count));
    }
    if (!complete) return false;
    size_t start = 0;
    while (start < text.size()) {
        size_t end = text.find('\n', start);
        if (end == std::string::npos) end = text.size();
        unsigned long long first = 0, last = 0;
        char permissions[6] = {};
        if (std::sscanf(text.c_str() + start, "%llx-%llx %5s", &first, &last, permissions) == 3 &&
            first < last && last <= UINTPTR_MAX && permissions[0] == 'r') {
            const int protection = PROT_READ | (permissions[1] == 'w' ? PROT_WRITE : 0) |
                (permissions[2] == 'x' ? PROT_EXEC : 0);
            ranges.push_back({static_cast<uintptr_t>(first), static_cast<uintptr_t>(last), protection});
        }
        start = end + 1;
    }
    return !ranges.empty();
}

bool patch_module(const ModuleView& module, const std::vector<MappingProtection>& mappings) {
    const ElfW(Dyn)* dynamic = nullptr;
    size_t dynamic_count = 0;
    for (ElfW(Half) index = 0; index < module.phnum; ++index) {
        const auto& segment = module.phdr[index];
        if (segment.p_type != PT_DYNAMIC) continue;
        uintptr_t address = 0;
        const size_t count = std::min<size_t>(segment.p_memsz / sizeof(ElfW(Dyn)), 2048);
        if (count != 0 && hookit::add_address(module.bias, static_cast<uintptr_t>(segment.p_vaddr), address) &&
            address % alignof(ElfW(Dyn)) == 0 &&
            module.contains(address, count * sizeof(ElfW(Dyn)))) {
            dynamic = reinterpret_cast<const ElfW(Dyn)*>(address);
            dynamic_count = count;
        }
    }
    if (dynamic == nullptr) return true;
    const ElfW(Sym)* symtab = nullptr;
    const char* strtab = nullptr;
    size_t strsz = 0;
    const void* jmprel = nullptr;
    size_t pltrelsz = 0;
    ElfW(Addr) pltrel = 0;
    const ElfW(Rel)* rel = nullptr;
    size_t relsz = 0;
    size_t relent = sizeof(ElfW(Rel));
    const ElfW(Rela)* rela = nullptr;
    size_t relasz = 0;
    size_t relaent = sizeof(ElfW(Rela));
    for (size_t index = 0; index < dynamic_count && dynamic[index].d_tag != DT_NULL; ++index) {
        const auto value = dynamic[index].d_un.d_ptr;
        switch (dynamic[index].d_tag) {
            case DT_SYMTAB: symtab = reinterpret_cast<const ElfW(Sym)*>(module.relocated(value)); break;
            case DT_STRTAB: strtab = reinterpret_cast<const char*>(module.relocated(value)); break;
            case DT_STRSZ: strsz = static_cast<size_t>(value); break;
            case DT_JMPREL: jmprel = reinterpret_cast<const void*>(module.relocated(value)); break;
            case DT_PLTRELSZ: pltrelsz = static_cast<size_t>(value); break;
            case DT_PLTREL: pltrel = value; break;
            case DT_REL: rel = reinterpret_cast<const ElfW(Rel)*>(module.relocated(value)); break;
            case DT_RELSZ: relsz = static_cast<size_t>(value); break;
            case DT_RELENT: relent = static_cast<size_t>(value); break;
            case DT_RELA: rela = reinterpret_cast<const ElfW(Rela)*>(module.relocated(value)); break;
            case DT_RELASZ: relasz = static_cast<size_t>(value); break;
            case DT_RELAENT: relaent = static_cast<size_t>(value); break;
            default: break;
        }
    }
    if (symtab == nullptr || strtab == nullptr || strsz == 0 || strsz > 64 * 1024 * 1024 ||
        reinterpret_cast<uintptr_t>(symtab) % alignof(ElfW(Sym)) != 0 ||
        !module.contains(reinterpret_cast<uintptr_t>(strtab), strsz)) return true;
    const size_t symbols = reinterpret_cast<uintptr_t>(strtab) > reinterpret_cast<uintptr_t>(symtab)
        ? (reinterpret_cast<uintptr_t>(strtab) - reinterpret_cast<uintptr_t>(symtab)) / sizeof(ElfW(Sym)) : 0;
    if (symbols == 0 || symbols > 64 * 1024 * 1024 / sizeof(ElfW(Sym)) ||
        !module.contains(reinterpret_cast<uintptr_t>(symtab), symbols * sizeof(ElfW(Sym)))) return true;
    bool complete = true;
    auto patch_table = [&](const auto* table, size_t size) {
        hookit::visit_relocations(table, size,
          [&](uintptr_t address, size_t bytes) { return module.contains(address, bytes); },
          [&](const auto& relocation) {
            const auto type = HOOKIT_R_TYPE(relocation.r_info);
            if (type != kRelocationJumpSlot && type != kRelocationGlobDat) return;
            const size_t symbol = HOOKIT_R_SYM(relocation.r_info);
            if (symbol == 0 || symbol >= symbols || symtab[symbol].st_shndx != SHN_UNDEF) return;
            const size_t name_offset = symtab[symbol].st_name;
            if (name_offset == 0 || name_offset >= strsz) return;
            const char* name = strtab + name_offset;
            // Never let strcmp run past a malformed string table.
            if (std::memchr(name, '\0', strsz - name_offset) == nullptr) return;
            for (const Redirect& redirect : kRedirects) {
                if (*redirect.real == nullptr || std::strcmp(name, redirect.name) != 0) continue;
                uintptr_t slot = 0;
                if (!hookit::add_address(module.bias, static_cast<uintptr_t>(relocation.r_offset), slot) ||
                    !module.contains(slot, sizeof(void*)) || (slot & (sizeof(void*) - 1)) != 0) continue;
                const int protection = mapping_protection(slot, mappings);
                // Code targets are a permanent rejection, not retryable work.
                // A newly loaded data slot missing from the maps snapshot or a
                // temporary mprotect failure must keep this request pending.
                if (protection & PROT_EXEC) continue;
                if (!(protection & PROT_READ) || !write_slot(slot, redirect.proxy, mappings)) {
                    complete = false;
                    stats.failures.fetch_add(1, std::memory_order_relaxed);
                }
            }
          });
    };
    // REL and RELA have different strides; never reinterpret an ARM32 REL table as RELA.
    if (relent == sizeof(ElfW(Rel))) {
        if (pltrel == DT_REL) patch_table(static_cast<const ElfW(Rel)*>(jmprel), pltrelsz);
        patch_table(rel, relsz);
    }
    if (relaent == sizeof(ElfW(Rela))) {
        if (pltrel == DT_RELA) patch_table(static_cast<const ElfW(Rela)*>(jmprel), pltrelsz);
        patch_table(rela, relasz);
    }
    return complete;
}

void restore_slots() {
    if (redirected_slots.empty() || real_iterate == nullptr) return;
    std::vector<MappingProtection> mappings;
    read_mapping_protections(mappings);
    // The linker owns module lifetimes while its iterator callback runs. A saved GOT address
    // can already have been unmapped by dlclose; never dereference it outside a live module.
    real_iterate([](dl_phdr_info* info, size_t size, void* opaque) -> int {
        if (info == nullptr || size < offsetof(dl_phdr_info, dlpi_phnum) + sizeof(info->dlpi_phnum) ||
            info->dlpi_phdr == nullptr || info->dlpi_phnum == 0 || info->dlpi_phnum > 128) return 0;
        const auto& mappings = *static_cast<const std::vector<MappingProtection>*>(opaque);
        ModuleView module{static_cast<uintptr_t>(info->dlpi_addr), info->dlpi_phdr, info->dlpi_phnum};
        for (const auto& slot : redirected_slots) {
            if (!module.contains(slot.first, sizeof(void*)) || !(mapping_protection(slot.first, mappings) & PROT_READ)) continue;
            void* current = __atomic_load_n(reinterpret_cast<void**>(slot.first), __ATOMIC_ACQUIRE);
            for (const auto& redirect : kRedirects) {
                if (current == redirect.proxy) { write_slot(slot.first, reinterpret_cast<void*>(slot.second), mappings); break; }
            }
        }
        return 0;
    }, &mappings);
    redirected_slots.clear();
}

void refresh_redirects() {
    const auto generation = load_requests.snapshot();
    const auto policy = std::atomic_load(&current_policy);
    if (!policy || !(enabled.load(std::memory_order_acquire) & hookit::kAll)) return;
    std::vector<MappingProtection> mappings;
    if (!read_mapping_protections(mappings)) {
        stats.failures.fetch_add(1, std::memory_order_relaxed);
        return;
    }
    stats.refreshes.fetch_add(1, std::memory_order_relaxed);
    struct Scope {
        const NativePolicy* policy;
        const std::vector<MappingProtection>* mappings;
        bool collect_ranges;
        bool complete = true;
        hookit::LoadedModuleRanges<uintptr_t> live;
    } scope{policy.get(), &mappings, !redirected_slots.empty(), true, {}};
    const int iteration = real_iterate([](dl_phdr_info* info, size_t size, void* opaque) -> int {
        auto& context = *static_cast<Scope*>(opaque);
        if (info == nullptr || size < offsetof(dl_phdr_info, dlpi_phnum) + sizeof(info->dlpi_phnum) ||
            info->dlpi_phdr == nullptr || info->dlpi_phnum == 0 || info->dlpi_phnum > 128) {
            context.live.invalidate();
            context.complete = false;
            return 0;
        }
        ModuleView module{static_cast<uintptr_t>(info->dlpi_addr), info->dlpi_phdr, info->dlpi_phnum};
        // Ownership includes skipped modules and non-readable PT_LOAD segments. A missing
        // /proc mapping is never sufficient evidence that a saved slot has been unloaded.
        if (context.collect_ranges) {
            for (ElfW(Half) index = 0; index < module.phnum; ++index) {
                const auto& segment = module.phdr[index];
                if (segment.p_type == PT_LOAD) context.live.add(module.bias,
                    static_cast<uintptr_t>(segment.p_vaddr), static_cast<uintptr_t>(segment.p_memsz));
            }
        }
        try {
            if (skipped_module(info->dlpi_name, *context.policy)) return 0;
            stats.modules.fetch_add(1, std::memory_order_relaxed);
            if (!patch_module(module, *context.mappings)) context.complete = false;
        } catch (...) {
            context.live.invalidate();
            enabled.store(0, std::memory_order_release);
            stats.failures.fetch_add(1, std::memory_order_relaxed);
            return 1;
        }
        return 0;
    }, &scope);
    scope.live.erase_unloaded(redirected_slots, iteration == 0);
    load_requests.complete(generation, iteration == 0 && scope.complete);
}

void native_module_loaded(const char*, void*) noexcept {
    struct PreserveErrno {
        int value = errno;
        ~PreserveErrno() { errno = value; }
    } preserve_errno;
    // Loader notifications can re-enter while resolve_redirects uses dlopen, or
    // race an explicit refresh holding install_mutex. Never wait under a loader
    // callback: the owner is already scanning the current loaded-module set.
    if (enabled.load(std::memory_order_acquire) == 0 ||
        configuration_process.load(std::memory_order_acquire) != raw(SYS_getpid)) return;
    load_requests.request();
    if (installing_redirects) return;
    try {
        std::unique_lock<std::mutex> lock(install_mutex, std::try_to_lock);
        if (!lock.owns_lock()) return;
        InstallationScope scope;
        refresh_redirects();
    } catch (...) {
        enabled.store(0, std::memory_order_release);
        stats.failures.fetch_add(1, std::memory_order_relaxed);
    }
}

bool resolve_redirects() {
    void* handle = dlopen("libc.so", RTLD_NOW | RTLD_LOCAL);
    void* owned = handle;
    if (handle == nullptr) handle = RTLD_DEFAULT;
    for (const Redirect& redirect : kRedirects) {
        if (*redirect.real != nullptr) continue;
        *redirect.real = dlsym(handle, redirect.name);
    }
    // dl_iterate_phdr lives in the linker; RTLD_DEFAULT resolves it when libc.so alone does not.
    if (real_iterate == nullptr) real_iterate = reinterpret_cast<int (*)(IterateCallback, void*)>(dlsym(RTLD_DEFAULT, "dl_iterate_phdr"));
    const bool resolved = real_open != nullptr && real_openat != nullptr && real_fopen != nullptr && real_iterate != nullptr;
    if (owned != nullptr) dlclose(owned);
    return resolved;
}
bool read_string(JNIEnv* env, jstring value, std::string& result) {
    if (value == nullptr) return false;
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return false;
    try { result = chars; }
    catch (...) { env->ReleaseStringUTFChars(value, chars); throw; }
    env->ReleaseStringUTFChars(value, chars);
    return true;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_configureHardening(
    JNIEnv* env, jobject, jint requested, jobjectArray paths, jstring module_apk, jobjectArray hidden) {
    if ((requested & ~hookit::kAll) != 0) return -EINVAL;
    const int process = static_cast<int>(raw(SYS_getpid));
    int expected = 0;
    configuration_process.compare_exchange_strong(expected, process, std::memory_order_acq_rel);
    if (configuration_process.load(std::memory_order_acquire) != process) {
        enabled.store(0, std::memory_order_release);
        return requested == 0 ? 0 : -ECHILD;
    }
    try {
    std::lock_guard<std::mutex> lock(install_mutex);
    InstallationScope scope;
    // Policy changes deactivate the proxies before replacing configuration. Import slots are
    // only redirected again after the new policy is published.
    enabled.store(0, std::memory_order_release);
    hookit::set_native_module_observer(nullptr);
    std::atomic_store(&current_policy, std::shared_ptr<const Configuration>{});
    restore_slots();
    if (requested == 0) return 0;
        auto policy = std::make_shared<Configuration>();
        if (!read_string(env, module_apk, policy->module_apk) || paths == nullptr) return -EINVAL;
        const auto length = env->GetArrayLength(paths);
        if (length > 128) return -EINVAL;
        for (jsize index = 0; index < length; ++index) {
            auto value = static_cast<jstring>(env->GetObjectArrayElement(paths, index));
            if (env->ExceptionCheck()) return -ENOMEM;
            std::string path;
            const bool read = read_string(env, value, path);
            if (value != nullptr) env->DeleteLocalRef(value);
            if (!read) return -EINVAL;
            auto normalized = hookit::normalize_absolute(path);
            if (!normalized || *normalized == "/") return -EINVAL;
            policy->paths.push_back(std::move(*normalized));
        }
        if (hidden == nullptr) return -EINVAL;
        const auto hidden_length = env->GetArrayLength(hidden);
        if (hidden_length > static_cast<jsize>(hookit::kMaxHiddenPackages)) return -EINVAL;
        for (jsize index = 0; index < hidden_length; ++index) {
            auto value = static_cast<jstring>(env->GetObjectArrayElement(hidden, index));
            if (env->ExceptionCheck()) return -ENOMEM;
            std::string package;
            const bool read = read_string(env, value, package);
            if (value != nullptr) env->DeleteLocalRef(value);
            const bool valid = read && hookit::valid_package_name(package);
            if (!valid) return -EINVAL;
            policy->hidden_packages.push_back(std::move(package));
        }
        Dl_info info{};
        if (dladdr(reinterpret_cast<void*>(native_init), &info) != 0 && info.dli_fname != nullptr)
            policy->own_library = info.dli_fname;
        if (!resolve_redirects()) return -ENOTSUP;
        int applied = 0;
        if (requested & (hookit::kFiles | hookit::kMaps)) {
            long opened;
            do { opened = raw(SYS_pipe2, pointer(policy->channel), O_CLOEXEC | O_NONBLOCK); }
            while (opened == -EINTR);
            if (opened < 0) policy->channel[0] = policy->channel[1] = -1;
        }
        // The pipe write lets the kernel inspect caller memory using ordinary read permissions.
        // Unlike self/mem, it does not force access through a PROT_NONE mapping.
        // Leave those groups inactive and report the applied mask to the Java caller.
        if (policy->channel[0] >= 0) applied |= requested & (hookit::kFiles | hookit::kMaps);
        applied |= requested & hookit::kLibraries;
        policy_generation.fetch_add(1, std::memory_order_acq_rel);
        std::atomic_store(&current_policy, std::shared_ptr<const Configuration>(std::move(policy)));
        enabled.store(applied, std::memory_order_release);
        hookit::set_native_module_observer(native_module_loaded);
        // A failed initial maps snapshot also needs the pending-only worker to
        // retry, even when no further dlopen notification arrives in this host.
        load_requests.request();
        refresh_redirects();
        return enabled.load(std::memory_order_acquire);
    } catch (const std::bad_alloc&) { enabled.store(0, std::memory_order_release); return -ENOMEM; }
    catch (...) { enabled.store(0, std::memory_order_release); return -EFAULT; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_nativeModuleNotificationsAvailable(JNIEnv*, jobject) {
    const auto api = hookit::framework_native_api();
    return api.version == hookit::kNativeApiVersion && api.hook_func != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_refreshPendingNativeHooks(JNIEnv*, jobject, jboolean force_scan) {
    if (configuration_process.load(std::memory_order_acquire) != raw(SYS_getpid)) return -ECHILD;
    if (enabled.load(std::memory_order_acquire) == 0) {
        // OFF clears the policy. A published policy with disabled proxies means
        // an exceptional refresh failed open and needs an explicit diagnosis.
        return std::atomic_load(&current_policy) ? -EIO : 0;
    }
    // Fallback uses the existing worker instead of hooking two more ART methods.
    // It is eventual refresh, not a guarantee before constructors or the first native call.
    if (force_scan == JNI_TRUE) load_requests.request();
    if (!load_requests.pending()) return 0;
    try {
        std::lock_guard<std::mutex> lock(install_mutex);
        InstallationScope scope;
        // A policy may have been intentionally switched OFF after the optimistic check.
        if (enabled.load(std::memory_order_acquire) == 0)
            return std::atomic_load(&current_policy) ? -EIO : 0;
        if (!load_requests.pending()) return 0;
        refresh_redirects();
    } catch (...) {
        enabled.store(0, std::memory_order_release);
        stats.failures.fetch_add(1, std::memory_order_relaxed);
    }
    return enabled.load(std::memory_order_acquire) != 0 ? 1 : -EIO;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_hardeningStats(JNIEnv* env, jobject) {
    char text[320];
    std::snprintf(text, sizeof(text), "refreshes=%llu modules=%llu slots=%llu rewrites=%llu failures=%llu maps=%llu smaps=%llu unix=%llu refresh_requests=%llu pending=%d active=%d",
        static_cast<unsigned long long>(stats.refreshes.load()), static_cast<unsigned long long>(stats.modules.load()),
        static_cast<unsigned long long>(stats.slots.load()), static_cast<unsigned long long>(stats.rewrites.load()),
        static_cast<unsigned long long>(stats.failures.load()),
        static_cast<unsigned long long>(stats.views[static_cast<size_t>(hookit::ProcKind::Maps)].load()),
        static_cast<unsigned long long>(stats.views[static_cast<size_t>(hookit::ProcKind::Smaps)].load()),
        static_cast<unsigned long long>(stats.views[static_cast<size_t>(hookit::ProcKind::NetUnix)].load()),
        static_cast<unsigned long long>(load_requests.snapshot()), load_requests.pending() ? 1 : 0,
        enabled.load(std::memory_order_acquire));
    return env->NewStringUTF(text);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_setHardeningBypass(JNIEnv*, jobject, jboolean bypass) {
    const bool previous = client_bypass;
    client_bypass = bypass == JNI_TRUE;
    return previous ? JNI_TRUE : JNI_FALSE;
}
