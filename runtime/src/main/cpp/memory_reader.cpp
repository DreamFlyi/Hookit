#include "direct_syscall.h"

#include <jni.h>
#include <cstdint>
#include <cstdio>
#include <fcntl.h>
#include <new>
#include <sys/uio.h>
#include <vector>

namespace {
using hookit::sys::raw;
using hookit::sys::pointer;
constexpr int kBlock = 65536;
constexpr size_t kMaxMaps = 4 * 1024 * 1024;

bool valid(JNIEnv* env, jlong address, jbyteArray output, jint size) {
    return address > 0 && static_cast<uint64_t>(address) <= UINTPTR_MAX && output != nullptr &&
        size > 0 && size <= kBlock && env->GetArrayLength(output) >= size &&
        static_cast<uint64_t>(address) <= UINTPTR_MAX - static_cast<uint64_t>(size);
}

jint deliver(JNIEnv* env, jbyteArray output, jint size, const uint8_t* buffer, long copied) {
    if (copied < 0) return static_cast<jint>(copied);
    if (copied != size) return -EFAULT;
    env->SetByteArrayRegion(output, 0, size, reinterpret_cast<const jbyte*>(buffer));
    return env->ExceptionCheck() ? -ENOMEM : size;
}

void maps_error(JNIEnv* env, long error) {
    char detail[96];
    std::snprintf(detail, sizeof(detail), "direct /proc/self/maps read failed (errno=%ld)", -error);
    jclass type = env->FindClass("java/io/IOException");
    if (type != nullptr) { env->ThrowNew(type, detail); env->DeleteLocalRef(type); }
}

class Descriptor {
public:
    explicit Descriptor(int fd) : fd_(fd) {}
    ~Descriptor() { if (fd_ >= 0) raw(SYS_close, fd_); }
    int get() const { return fd_; }
    Descriptor(const Descriptor&) = delete;
    Descriptor& operator=(const Descriptor&) = delete;
private:
    int fd_;
};
}  // namespace

// Kernel copies return EFAULT for stale ART pointers. Never dereference a cookie
// in C++ or install process-wide signal handlers to recover from a bad pointer.
extern "C" JNIEXPORT jint JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_copy(JNIEnv* env, jobject, jlong address,
                                                 jbyteArray output, jint size) {
    if (!valid(env, address, output, size)) return -EINVAL;
    uint8_t buffer[kBlock];
    iovec local{buffer, static_cast<size_t>(size)};
    iovec remote{reinterpret_cast<void*>(static_cast<uintptr_t>(address)), static_cast<size_t>(size)};
    const long pid = raw(SYS_getpid);
    if (pid < 0) return static_cast<jint>(pid);
    long copied;
    do { copied = raw(SYS_process_vm_readv, pid, pointer(&local), 1, pointer(&remote), 1, 0); }
    while (copied == -EINTR);
    return deliver(env, output, size, buffer, copied);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_openProcMemory(JNIEnv*, jobject) {
    long fd;
    do { fd = raw(SYS_openat, AT_FDCWD, pointer("/proc/self/mem"), O_RDONLY | O_CLOEXEC); }
    while (fd == -EINTR);
    return static_cast<jint>(fd);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_copyProcMemory(JNIEnv* env, jobject, jint fd,
    jlong address, jbyteArray output, jint size) {
    if (fd < 0 || !valid(env, address, output, size)) return -EINVAL;
    uint8_t buffer[kBlock];
    long copied;
    do { copied = hookit::sys::pread(fd, buffer, static_cast<size_t>(size), static_cast<uint64_t>(address)); }
    while (copied == -EINTR);
    return deliver(env, output, size, buffer, copied);
}

extern "C" JNIEXPORT void JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_closeProcMemory(JNIEnv*, jobject, jint fd) {
    // Linux releases the descriptor even when close returns EINTR. Never retry:
    // another host thread could already have reused the descriptor number.
    if (fd >= 0) raw(SYS_close, fd);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dreamfly_hookit_runtime_NativeMemory_readMaps(JNIEnv* env, jobject) {
    long opened;
    do { opened = raw(SYS_openat, AT_FDCWD, pointer("/proc/self/maps"), O_RDONLY | O_CLOEXEC); }
    while (opened == -EINTR);
    if (opened < 0) { maps_error(env, opened); return nullptr; }
    Descriptor file(static_cast<int>(opened));
    try {
        std::vector<jbyte> content;
        jbyte buffer[8192];
        while (content.size() <= kMaxMaps) {
            const long count = raw(SYS_read, file.get(), pointer(buffer), sizeof(buffer));
            if (count == -EINTR) continue;
            if (count < 0) { maps_error(env, count); return nullptr; }
            if (count == 0) {
                auto output = env->NewByteArray(static_cast<jsize>(content.size()));
                if (output != nullptr && !content.empty()) env->SetByteArrayRegion(output, 0,
                    static_cast<jsize>(content.size()), content.data());
                return output;
            }
            if (static_cast<size_t>(count) > kMaxMaps - content.size()) {
                maps_error(env, -EFBIG); return nullptr;
            }
            content.insert(content.end(), buffer, buffer + count);
        }
    } catch (const std::bad_alloc&) { maps_error(env, -ENOMEM); }
    catch (...) { maps_error(env, -EIO); }
    return nullptr;
}
