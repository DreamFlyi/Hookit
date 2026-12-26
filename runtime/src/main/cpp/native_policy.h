#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace hookit {
constexpr int kFiles = 1;
constexpr int kMaps = 2;
constexpr int kLibraries = 4;
constexpr int kAll = kFiles | kMaps | kLibraries;
constexpr size_t kMaxPath = 4096;
// The JNI payload combines the built-in catalog with up to 256 user additions.
constexpr size_t kMaxHiddenPackages = 512;
constexpr size_t kMaxMaps = 4 * 1024 * 1024;
// smaps carries ~30 lines per mapping and routinely exceeds kMaxMaps in large processes.
constexpr size_t kMaxSmaps = 32 * 1024 * 1024;

struct NativePolicy {
    std::vector<std::string> paths;
    std::string module_apk;
    std::string own_library;
    /** Packages whose install directories and shared-storage residue answer "absent". */
    std::vector<std::string> hidden_packages;
};

/** Pseudo-files whose contents are rewritten for observers outside the module. */
enum class ProcKind : uint8_t { None, Maps, Smaps, NetUnix };

// Line-oriented filter over /proc text with bounded memory: the caller feeds complete lines,
// flushes [out] whenever it grows, and reads [changed] at the end to decide whether anything
// was rewritten at all.
class ProcView {
public:
    ProcView(ProcKind kind, const NativePolicy& policy);
    ~ProcView();
    ProcView(const ProcView&) = delete;
    ProcView& operator=(const ProcView&) = delete;
    void push(std::string_view line, bool newline, std::string& out);
    void finish(std::string& out);
    bool changed() const;
private:
    struct State;
    State* state_;
};

std::optional<std::string> normalize_absolute(std::string_view path);
/** In-place absolute path in length+1 writable bytes; invalid input returns zero unchanged. */
size_t normalize_buffer(char* path, size_t length) noexcept;
bool hidden_path(std::string_view path, const NativePolicy& policy);
/** True for a hidden package's own directories (data, user, install, Android/data, obb). */
bool hidden_package_path(std::string_view path, const std::vector<std::string>& packages);
bool valid_package_name(std::string_view name);
/** True for paths that must stay invisible through open/stat/readlink probes. */
bool hidden_probe(std::string_view path, const NativePolicy& policy);
bool own_maps(std::string_view path, int pid);
ProcKind own_proc(std::string_view path, int pid);
bool hidden_library(std::string_view path, const NativePolicy& policy);
bool runtime_reader(std::string_view path, const NativePolicy& policy);
// Preserve VMA ranges and permissions; replace confirmed module file identities with rows that
// carry no framework token. Executable rows adopt an ART JIT label so that integrity scanners do
// not report an anonymous executable mapping. Adjacent hidden rows with identical permissions
// merge only when their addresses touch and [merge] is set.
std::string filter_maps(std::string_view input, const NativePolicy& policy, bool merge = true);
std::string filter_proc(std::string_view input, ProcKind kind, const NativePolicy& policy);
}  // namespace hookit
