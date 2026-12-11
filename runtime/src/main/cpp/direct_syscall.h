#pragma once

#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <sys/syscall.h>

// Hidden assembly entry: kernel ABI, raw negative errno, no libc syscall() PLT.
extern "C" __attribute__((visibility("hidden"))) long hookit_syscall6(
    long number, long a0, long a1, long a2, long a3, long a4, long a5);

namespace hookit::sys {
inline long raw(long number, long a0 = 0, long a1 = 0, long a2 = 0,
                long a3 = 0, long a4 = 0, long a5 = 0) {
    return hookit_syscall6(number, a0, a1, a2, a3, a4, a5);
}

template <typename T> inline long pointer(T* value) { return reinterpret_cast<long>(value); }

// For code that exposes ordinary libc-style errno semantics to the host.
inline long result(long value) {
    if (value < 0 && value >= -4095) { errno = static_cast<int>(-value); return -1; }
    return value;
}

inline long pread(int fd, void* output, size_t size, uint64_t offset) {
#if defined(__arm__)
    // AAPCS EABI aligns a 64-bit syscall argument to an even register pair.
    return raw(SYS_pread64, fd, pointer(output), static_cast<long>(size), 0,
        static_cast<long>(offset & 0xffffffffU), static_cast<long>(offset >> 32));
#elif defined(__aarch64__)
    return raw(SYS_pread64, fd, pointer(output), static_cast<long>(size), static_cast<long>(offset));
#else
#error "Hookit direct syscalls support ARM32 and ARM64 only"
#endif
}
}  // namespace hookit::sys
