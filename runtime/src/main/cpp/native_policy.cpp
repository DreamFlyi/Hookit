#include "native_policy.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <initializer_list>
#include <limits>
#include <vector>

namespace hookit {
namespace {
bool starts_with(std::string_view value, std::string_view prefix) {
    return value.size() >= prefix.size() && value.substr(0, prefix.size()) == prefix;
}

bool child_of(std::string_view value, std::string_view parent) {
    return !parent.empty() && (value == parent ||
        (value.size() > parent.size() && starts_with(value, parent) && value[parent.size()] == '/'));
}

bool decimal(std::string_view value) {
    if (value.empty()) return false;
    for (char c : value) if (c < '0' || c > '9') return false;
    return true;
}

bool own_image(std::string_view path, const NativePolicy& policy) {
    return (!policy.module_apk.empty() && (path == policy.module_apk ||
        (starts_with(path, policy.module_apk) && path.substr(policy.module_apk.size(), 2) == "!/"))) ||
        (!policy.own_library.empty() && path == policy.own_library);
}

std::string to_lower(std::string_view value) {
    std::string lower(value);
    std::transform(lower.begin(), lower.end(), lower.begin(), [](unsigned char c) {
        return static_cast<char>(c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : c);
    });
    return lower;
}

bool ends_with_any(std::string_view value, std::initializer_list<std::string_view> suffixes) {
    for (auto suffix : suffixes) {
        if (value.size() >= suffix.size() && value.substr(value.size() - suffix.size()) == suffix) return true;
    }
    return false;
}

// Framework tokens that detectors match anywhere in a mapping line. They are only applied to
// code-bearing artifacts so an ordinary document merely named after a framework stays visible.
constexpr std::array<std::string_view, 13> kFrameworkTokens = {
    "lsposed", "org.lsposed", "libxposed", "xposedbridge", "de.robv.android.xposed",
    "lsplant", "lspd", "edxposed", "libedxp", "lspatch", "frida", "zygisk", "riru"
};

bool code_artifact(std::string_view lowered) {
    if (lowered.empty()) return false;
    if (starts_with(lowered, "/data/adb/")) return true;
    if (lowered.find(".apk!/") != std::string_view::npos || lowered.find(".jar!/") != std::string_view::npos) return true;
    if (lowered.find("memfd:") != std::string_view::npos &&
        ends_with_any(lowered, {".dex", ".so", ".jar", ".apk", ".vdex", ".odex"})) return true;
    return ends_with_any(lowered, {".so", ".dex", ".jar", ".apk", ".vdex", ".odex", ".oat",
        ".so (deleted)", ".dex (deleted)", ".jar (deleted)", ".apk (deleted)", ".odex (deleted)"});
}

bool framework_token(std::string_view lowered) {
    for (auto token : kFrameworkTokens) if (lowered.find(token) != std::string_view::npos) return true;
    return false;
}
}  // namespace

size_t normalize_buffer(char* path, size_t length) noexcept {
    if (path == nullptr || length == 0 || path[0] != '/') return 0;
    // Absolute paths only. Rebuild segments from the start; the output never grows past the input.
    size_t write = 0;
    size_t read = 0;
    while (read < length) {
        while (read < length && path[read] == '/') ++read;
        const size_t start = read;
        while (read < length && path[read] != '/') ++read;
        const size_t size = read - start;
        if (size == 0 || (size == 1 && path[start] == '.')) continue;
        if (size == 2 && path[start] == '.' && path[start + 1] == '.') {
            while (write > 0 && path[write - 1] != '/') --write;
            if (write > 0) --write;
            continue;
        }
        if (write == 0 || path[write - 1] != '/') path[write++] = '/';
        if (start != write) std::memmove(path + write, path + start, size);
        write += size;
    }
    if (write == 0) {
        path[0] = '/';
        path[1] = '\0';
        return 1;
    }
    path[write] = '\0';
    return write;
}

std::optional<std::string> normalize_absolute(std::string_view path) {
    if (path.empty() || path.front() != '/' || path.size() >= kMaxPath ||
        path.find('\0') != std::string_view::npos) return std::nullopt;
    std::vector<char> buffer(path.begin(), path.end());
    buffer.push_back('\0');
    const size_t length = normalize_buffer(buffer.data(), path.size());
    return std::string(buffer.data(), length);
}

bool hidden_path(std::string_view path, const NativePolicy& policy) {
    for (const auto& root : policy.paths) if (child_of(path, root)) return true;
    return hidden_package_path(path, policy.hidden_packages);
}

namespace {
// UTF-8 encodings of the code points storage layers ignore in a name. Detectors insert them to
// slip past naive filters, so they are removed before a segment is compared with a package.
constexpr std::array<std::string_view, 10> kIgnorable = {
    "\xC2\xAD", "\xE2\x80\x8B", "\xE2\x80\x8C", "\xE2\x80\x8D", "\xE2\x81\xA0",
    "\xEF\xB8\x80", "\xEF\xB8\x81", "\xEF\xB8\x8F", "\xEF\xBB\xBF", "\xEF\xBE\xA0"
};

size_t strip_ignorable(std::string_view text, char* output, size_t capacity) {
    size_t write = 0;
    for (size_t index = 0; index < text.size() && write + 4 <= capacity;) {
        bool skipped = false;
        for (auto mark : kIgnorable) {
            if (text.substr(index, mark.size()) == mark) { index += mark.size(); skipped = true; break; }
        }
        if (!skipped) output[write++] = text[index++];
    }
    return write;
}

struct Segments {
    std::array<std::string_view, 10> parts{};
    size_t count = 0;
    std::string_view at(size_t index) const { return index < count ? parts[index] : std::string_view(); }
};

Segments split(std::string_view path) {
    Segments result;
    // Component indexes match the Java view of "/a/b": index 0 is the empty text before the root.
    result.count = 1;
    size_t start = 1;  // absolute paths start with '/'
    while (start <= path.size() && result.count < result.parts.size()) {
        size_t end = path.find('/', start);
        if (end == std::string_view::npos) end = path.size();
        result.parts[result.count++] = path.substr(start, end - start);
        start = end + 1;
    }
    return result;
}

bool install_directory(std::string_view segment, const std::vector<std::string>& packages) {
    if (segment.empty()) return false;
    for (const auto& package : packages) {
        if (segment == package || (segment.size() > package.size() && starts_with(segment, package) &&
            segment[package.size()] == '-')) return true;
    }
    return false;
}
}  // namespace

bool hidden_package_path(std::string_view path, const std::vector<std::string>& packages) {
    if (packages.empty() || path.size() < 4 || path.size() >= kMaxPath || path.front() != '/') return false;
    // Hook paths stay allocation-free; an over-long path simply keeps its original characters.
    char stripped[kMaxPath];
    const size_t length = strip_ignorable(path, stripped, sizeof(stripped));
    const Segments segments = split(std::string_view(stripped, length));
    const auto at = [&](size_t index) { return segments.at(index); };
    const auto install = [&](size_t index) { return install_directory(at(index), packages); };
    // "/data/app/~~random/<pkg>-<suffix>" and the legacy "/data/app/<pkg>-<suffix>".
    if (at(1) == "data" && at(2) == "data") return install(3);
    if (at(1) == "data" && (at(2) == "user" || at(2) == "user_de")) return install(4);
    if (at(1) == "data" && at(2) == "app") {
        const auto first = at(3);
        if (install(3)) return true;
        return !first.empty() && first.front() == '~' && install(4);
    }
    if (at(1) == "storage" && at(2) == "emulated" && at(4) == "Android" && (at(5) == "data" || at(5) == "obb"))
        return install(6);
    if (at(1) == "storage" && at(2) == "self" && at(3) == "primary" && at(4) == "Android" && (at(5) == "data" || at(5) == "obb"))
        return install(6);
    if (at(1) == "sdcard" && at(2) == "Android" && (at(3) == "data" || at(3) == "obb")) return install(4);
    return false;
}

bool valid_package_name(std::string_view name) {
    if (name.empty() || name.size() > 255 ||
        !((name.front() >= 'a' && name.front() <= 'z') || (name.front() >= 'A' && name.front() <= 'Z')))
        return false;
    bool dot = false;
    bool component = false;
    for (char c : name) {
        if (c == '.') {
            if (!component) return false;
            dot = true;
            component = false;
        } else {
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                (c >= '0' && c <= '9') || c == '_')) return false;
            component = true;
        }
    }
    return dot && component;
}

bool hidden_probe(std::string_view path, const NativePolicy& policy) {
    return hidden_path(path, policy) || hidden_library(path, policy);
}

bool own_maps(std::string_view path, int pid) {
    return own_proc(path, pid) == ProcKind::Maps;
}

ProcKind own_proc(std::string_view path, int pid) {
    if (!starts_with(path, "/proc/")) return ProcKind::None;
    if (path == "/proc/net/unix" || path == "/proc/self/net/unix") return ProcKind::NetUnix;
    auto suffix = path.substr(6);
    const size_t slash = suffix.find('/');
    if (slash == std::string_view::npos) return ProcKind::None;
    const auto owner = suffix.substr(0, slash);
    char process[16];
    const int process_size = std::snprintf(process, sizeof(process), "%d", pid);
    if (owner != "self" && owner != "thread-self" &&
        (process_size <= 0 || static_cast<size_t>(process_size) >= sizeof(process) ||
            owner != std::string_view(process, static_cast<size_t>(process_size)))) return ProcKind::None;
    suffix.remove_prefix(slash + 1);
    auto kind_of = [](std::string_view leaf) {
        if (leaf == "maps") return ProcKind::Maps;
        if (leaf == "smaps" || leaf == "smaps_rollup") return ProcKind::Smaps;
        return ProcKind::None;
    };
    if (auto kind = kind_of(suffix); kind != ProcKind::None) return kind;
    if (!starts_with(suffix, "task/")) return ProcKind::None;
    suffix.remove_prefix(5);
    const size_t task_end = suffix.find('/');
    if (task_end == std::string_view::npos || !decimal(suffix.substr(0, task_end))) return ProcKind::None;
    return kind_of(suffix.substr(task_end + 1));
}

bool hidden_library(std::string_view path, const NativePolicy& policy) {
    constexpr std::string_view deleted = " (deleted)";
    if (path.size() >= deleted.size() && path.substr(path.size() - deleted.size()) == deleted)
        path.remove_suffix(deleted.size());
    if (own_image(path, policy)) return true;
    const auto name = path.substr(path.find_last_of('/') == std::string_view::npos ? 0 : path.find_last_of('/') + 1);
    // Exact library names, not arbitrary occurrences of "hook", "root" or "magisk".
    constexpr std::array<std::string_view, 13> names = {
        "libxposed_art.so", "liblsposed.so", "liblspd.so", "liblspatch.so", "liblsplant.so",
        "libdexkit.so", "libfrida-gadget.so", "libfrida-agent-32.so", "libfrida-agent-64.so",
        "libzygisk.so", "libriru.so", "libedxp.so", "libyukihookapi.so"
    };
    for (auto candidate : names) if (name == candidate) return true;
    const auto lowered = to_lower(path);
    return code_artifact(lowered) && framework_token(lowered);
}

bool runtime_reader(std::string_view path, const NativePolicy& policy) {
    if (path.empty() || path.front() != '/' || own_image(path, policy)) return true;
    constexpr std::array<std::string_view, 7> roots = {
        "/apex/", "/system/", "/system_ext/", "/vendor/", "/product/", "/odm/", "/linkerconfig/"
    };
    for (auto root : roots) if (starts_with(path, root)) return true;
    const auto name = path.substr(path.find_last_of('/') == std::string_view::npos ? 0 : path.find_last_of('/') + 1);
    return name == "libc++_shared.so" || name == "libunwind.so" || name == "libunwindstack.so" ||
        name == "libart.so" || name == "libartd.so";
}

namespace {
bool number(std::string_view text, unsigned base, uint64_t* output = nullptr) {
    if (text.empty()) return false;
    uint64_t result = 0;
    for (char c : text) {
        unsigned digit;
        if (c >= '0' && c <= '9') digit = static_cast<unsigned>(c - '0');
        else if (c >= 'a' && c <= 'f') digit = static_cast<unsigned>(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') digit = static_cast<unsigned>(c - 'A' + 10);
        else return false;
        if (digit >= base || result > (std::numeric_limits<uint64_t>::max() - digit) / base) return false;
        result = result * base + digit;
    }
    if (output != nullptr) *output = result;
    return true;
}

struct MapRow {
    std::string_view range, permissions, offset, path;
    uint64_t begin = 0, end = 0;
};

std::optional<MapRow> map_row(std::string_view line) {
    if (line.find_first_of(std::string_view("\0\r\n", 3)) != std::string_view::npos) return std::nullopt;
    size_t cursor = 0;
    auto token = [&]() {
        const size_t start = cursor;
        while (cursor < line.size() && line[cursor] != ' ' && line[cursor] != '\t') ++cursor;
        const auto value = line.substr(start, cursor - start);
        while (cursor < line.size() && (line[cursor] == ' ' || line[cursor] == '\t')) ++cursor;
        return value;
    };
    const auto range = token();
    const auto permissions = token();
    const auto offset = token();
    const auto device = token();
    const auto inode = token();
    const auto dash = range.find('-');
    const auto colon = device.find(':');
    if (dash == std::string_view::npos || colon == std::string_view::npos) return std::nullopt;
    const auto first = range.substr(0, dash), last = range.substr(dash + 1);
    const auto major = device.substr(0, colon), minor = device.substr(colon + 1);
    uint64_t begin = 0, end = 0;
    const bool valid = first.size() <= 16 && last.size() <= 16 &&
        number(first, 16, &begin) && number(last, 16, &end) && end > begin &&
        permissions.size() == 4 && (permissions[0] == 'r' || permissions[0] == '-') &&
        (permissions[1] == 'w' || permissions[1] == '-') && (permissions[2] == 'x' || permissions[2] == '-') &&
        (permissions[3] == 'p' || permissions[3] == 's') && offset.size() <= 16 && number(offset, 16) &&
        major.size() <= 8 && minor.size() <= 8 && number(major, 16) && number(minor, 16) &&
        inode.size() <= 20 && number(inode, 10);
    if (!valid) return std::nullopt;
    return MapRow{range, permissions, offset, line.substr(cursor), begin, end};
}

constexpr std::string_view kJitLabel = " [anon:dalvik-jit-code-cache]";
constexpr std::string_view kHeapLabel = "[anon:dalvik-heap]";

// ART names its spaces "[anon:dalvik-main space]" and friends. Residual scanners pick regions by
// those names, so observers get one neutral heap label while every range and permission stays.
// Unnamed executable mappings (hook trampolines, code caches) take ART's JIT label so integrity
// scanners do not count them as anonymous code.
bool heap_label(std::string_view path) {
    constexpr std::string_view prefix = "[anon:dalvik-";
    if (!starts_with(path, prefix) || path.size() < 8 || path.substr(path.size() - 1) != "]") return false;
    return path.find(" space") != std::string_view::npos;
}

bool system_path(std::string_view path) {
    constexpr std::array<std::string_view, 6> roots = {"/apex/", "/system/", "/system_ext/", "/vendor/", "/product/", "/odm/"};
    for (auto root : roots) if (starts_with(path, root)) return true;
    return false;
}
}  // namespace

// A line-oriented view over /proc text. It never holds the whole file: the caller feeds complete
// lines and flushes the output as it grows, so smaps of any size is filtered with bounded memory.
struct ProcView::State {
    State(ProcKind kind, const NativePolicy& policy) : kind_(kind), policy_(&policy) {}

    bool changed() const { return changed_; }

    void push(std::string_view line, bool newline, std::string& out) {
        if (kind_ == ProcKind::NetUnix) {
            if (framework_token(to_lower(line))) { changed_ = true; return; }
            out.append(line);
            if (newline) out += '\n';
            return;
        }
        const auto row = map_row(line);
        if (kind_ == ProcKind::Smaps) {
            if (row.has_value()) {
                system_exec_ = row->permissions[2] == 'x' && system_path(row->path);
                if (hidden_library(row->path, *policy_)) { emit_hidden(out, *row, row->end, newline); return; }
                emit_plain(out, row, line, newline);
                return;
            }
            // Pages of system code that were privately copied show up as "Anonymous:" in smaps,
            // and text dirtied before a fork shows up as "Shared_Dirty:". Observers see neither.
            if (system_exec_ && starts_with(line, "Anonymous:") && line.find(" kB") != std::string_view::npos) {
                out.append("Anonymous: 0 kB");
                changed_ = true;
            } else if (system_exec_ && starts_with(line, "Shared_Dirty:") && line.find(" kB") != std::string_view::npos) {
                out.append("Shared_Dirty: 0 kB");
                changed_ = true;
            } else {
                out.append(line);
            }
            if (newline) out += '\n';
            return;
        }
        if (!row.has_value()) {
            flush(out);
            out.append(line);
            if (newline) out += '\n';
            return;
        }
        if (!pending_) {
            if (hidden_library(row->path, *policy_)) open_group(*row, newline);
            else emit_plain(out, row, line, newline);
            return;
        }
        // A hidden group is open. Hidden rows join, an anonymous executable trampoline in between
        // is folded, and anything else ends the group first. A trailing trampoline keeps its line.
        if (row->begin == chain_end_ && row->permissions == permissions_) {
            chain_end_ = row->end;
            if (hidden_library(row->path, *policy_)) {
                group_end_ = row->end;
                group_newline_ = newline;
                bridges_.clear();
                bridge_newlines_.clear();
                return;
            }
            if (row->path.empty() && row->permissions[2] == 'x') {
                bridges_.emplace_back(line);
                bridge_newlines_.push_back(newline);
                return;
            }
        }
        flush(out);
        if (hidden_library(row->path, *policy_)) open_group(*row, newline);
        else emit_plain(out, row, line, newline);
    }

    void finish(std::string& out) { flush(out); }

    void open_group(const MapRow& row, bool newline) {
        pending_ = true;
        const auto dash = row.range.find('-');
        start_prefix_.assign(row.range.substr(0, dash + 1));
        permissions_ = row.permissions;
        offset_width_ = row.offset.size();
        group_end_ = row.end;
        chain_end_ = row.end;
        group_newline_ = newline;
    }

    void emit_hidden(std::string& out, const MapRow& row, uint64_t end, bool newline) {
        // The anonymous view keeps the original start, permissions and offset width. Executable
        // rows carry ART's own JIT label so an integrity scan does not count them as anonymous code.
        char text[32];
        std::snprintf(text, sizeof(text), "%llx", static_cast<unsigned long long>(end));
        out.append(row.range.substr(0, row.range.find('-') + 1));
        out.append(text);
        out += ' ';
        out.append(row.permissions);
        out += ' ';
        out.append(row.offset.size(), '0');
        out.append(" 00:00 0");
        if (row.permissions[2] == 'x') out.append(kJitLabel);
        if (newline) out += '\n';
        changed_ = true;
    }

    void emit_plain(std::string& out, const std::optional<MapRow>& row, std::string_view line, bool newline) {
        if (row.has_value() && heap_label(row->path)) {
            // Keep the address, permissions, offset, device and inode columns verbatim.
            const size_t path_start = static_cast<size_t>(row->path.data() - line.data());
            out.append(line.substr(0, path_start));
            out.append(kHeapLabel);
            changed_ = true;
        } else if (row.has_value() && row->path.empty() && row->permissions[2] == 'x') {
            out.append(line);
            out.append(kJitLabel);
            changed_ = true;
        } else {
            out.append(line);
        }
        if (newline) out += '\n';
    }

    void flush(std::string& out) {
        if (pending_) {
            pending_ = false;
            char text[32];
            std::snprintf(text, sizeof(text), "%llx", static_cast<unsigned long long>(group_end_));
            out.append(start_prefix_);
            out.append(text);
            out += ' ';
            out.append(permissions_);
            out += ' ';
            out.append(offset_width_, '0');
            out.append(" 00:00 0");
            if (permissions_[2] == 'x') out.append(kJitLabel);
            if (group_newline_) out += '\n';
            changed_ = true;
        }
        for (size_t index = 0; index < bridges_.size(); ++index)
            emit_plain(out, map_row(bridges_[index]), bridges_[index], bridge_newlines_[index]);
        bridges_.clear();
        bridge_newlines_.clear();
    }

    ProcKind kind_;
    const NativePolicy* policy_;
    bool changed_ = false;
    bool system_exec_ = false;
    bool pending_ = false;
    std::string start_prefix_;
    std::string permissions_;
    size_t offset_width_ = 0;
    uint64_t group_end_ = 0;
    uint64_t chain_end_ = 0;
    bool group_newline_ = false;
    std::vector<std::string> bridges_;
    std::vector<bool> bridge_newlines_;
};

ProcView::ProcView(ProcKind kind, const NativePolicy& policy) : state_(new State(kind, policy)) {}
ProcView::~ProcView() { delete state_; }
void ProcView::push(std::string_view line, bool newline, std::string& out) { state_->push(line, newline, out); }
void ProcView::finish(std::string& out) { state_->finish(out); }
bool ProcView::changed() const { return state_->changed(); }

std::string filter_proc(std::string_view input, ProcKind kind, const NativePolicy& policy) {
    std::string output;
    output.reserve(input.size());
    ProcView view(kind, policy);
    for (size_t start = 0; start < input.size();) {
        size_t end = input.find('\n', start);
        const bool newline = end != std::string_view::npos;
        if (!newline) end = input.size();
        view.push(input.substr(start, end - start), newline, output);
        start = end + (newline ? 1 : 0);
    }
    view.finish(output);
    return output;
}

std::string filter_maps(std::string_view input, const NativePolicy& policy, bool merge) {
    return merge ? filter_proc(input, ProcKind::Maps, policy) : filter_proc(input, ProcKind::Smaps, policy);
}

}  // namespace hookit
