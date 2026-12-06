#include <jni.h>
#include <android/log.h>

#include <cerrno>
#include <csignal>
#include <cstring>
#include <mutex>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

extern char** environ;

namespace {
constexpr const char* kTag = "NSUNR";
std::mutex g_processMutex;
pid_t g_child = -1;

void logErrno(const char* operation, int error) {
    __android_log_print(ANDROID_LOG_ERROR, kTag, "%s failed: %s",
                        operation, std::strerror(error));
}

bool isOverriddenEnvironment(const std::string& item) {
    const auto separator = item.find('=');
    if (separator == std::string::npos) return false;
    const std::string_view key(item.data(), separator);
    constexpr std::string_view overridden[] = {
        "HOME", "WINEPREFIX", "WINELOADER", "WINESERVER",
        "BOX64_LD_LIBRARY_PATH", "LD_LIBRARY_PATH", "TMPDIR",
        "XDG_RUNTIME_DIR", "DISPLAY", "PULSE_SERVER", "PATH",
        "BOX64_DYNAREC_BIGBLOCK", "BOX64_DYNAREC_SAFEFLAGS",
        "BOX64_DYNAREC_FASTNAN", "BOX64_DYNAREC_FASTROUND",
        "BOX64_DYNAREC_STRONGMEM", "BOX64_PREFER_WRAPPED",
        "WINEDEBUG", "BOX64_LOG", "BOX64_NOBANNER",
        "DXVK_LOG_LEVEL", "MESA_NO_ERROR", "DXVK_FRAME_RATE"
    };
    for (const auto candidate : overridden) {
        if (key == candidate) return true;
    }
    return false;
}

std::vector<std::string> makeEnvironment(const std::string& root) {
    std::vector<std::string> values;
    for (char** current = environ; current != nullptr && *current != nullptr; ++current) {
        std::string item(*current);
        if (!isOverriddenEnvironment(item)) values.push_back(std::move(item));
    }

    const std::string libraryPath = root + "/lib:" + root + "/lib64";
    const std::string temporaryPath = root + "/tmp";
    const std::pair<const char*, std::string> overrides[] = {
        {"HOME", root},
        {"WINEPREFIX", root + "/wineprefix"},
        {"WINELOADER", root + "/bin/wine64"},
        {"WINESERVER", root + "/bin/wineserver"},
        {"BOX64_LD_LIBRARY_PATH", libraryPath},
        {"LD_LIBRARY_PATH", libraryPath},
        {"TMPDIR", temporaryPath},
        {"XDG_RUNTIME_DIR", temporaryPath},
        {"DISPLAY", ":0"},
        {"PULSE_SERVER", "127.0.0.1"},
        {"PATH", root + "/bin:/system/bin:/system/xbin"},
        {"BOX64_DYNAREC_BIGBLOCK", "1"},
        {"BOX64_DYNAREC_SAFEFLAGS", "0"},
        {"BOX64_DYNAREC_FASTNAN", "1"},
        {"BOX64_DYNAREC_FASTROUND", "1"},
        {"BOX64_DYNAREC_STRONGMEM", "0"},
        {"BOX64_PREFER_WRAPPED", "1"},
        {"WINEDEBUG", "-all"},
        {"BOX64_LOG", "0"},
        {"BOX64_NOBANNER", "1"},
        {"DXVK_LOG_LEVEL", "none"},
        {"MESA_NO_ERROR", "1"},
        {"DXVK_FRAME_RATE", "30"}
    };

    values.reserve(values.size() + (sizeof(overrides) / sizeof(overrides[0])));
    for (const auto& item : overrides) {
        values.emplace_back(std::string(item.first) + "=" + item.second);
    }
    return values;
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_nsunr_runtime_MainActivity_00024NativeBridge_startRuntime(
    JNIEnv* env, jclass, jstring rootPath, jstring gamePath) {
    if (rootPath == nullptr || gamePath == nullptr) return -EINVAL;

    const char* rootChars = env->GetStringUTFChars(rootPath, nullptr);
    if (rootChars == nullptr) return -ENOMEM;
    std::string root(rootChars);
    env->ReleaseStringUTFChars(rootPath, rootChars);

    const char* gameChars = env->GetStringUTFChars(gamePath, nullptr);
    if (gameChars == nullptr) return -ENOMEM;
    std::string game(gameChars);
    env->ReleaseStringUTFChars(gamePath, gameChars);

    if (root.empty() || game.empty()) return -EINVAL;

    const std::string box64 = root + "/bin/box64";
    const std::string wine = root + "/bin/wine64";
    const std::string workingDirectory = root + "/drive_c/game";

    std::vector<std::string> environment;
    std::vector<char*> environmentPointers;
    std::vector<char*> arguments;
    try {
        environment = makeEnvironment(root);
        environmentPointers.reserve(environment.size() + 1);
        for (auto& item : environment) environmentPointers.push_back(item.data());
        environmentPointers.push_back(nullptr);

        arguments = {const_cast<char*>(box64.c_str()),
                     const_cast<char*>(wine.c_str()),
                     const_cast<char*>(game.c_str()), nullptr};
    } catch (...) {
        return -ENOMEM;
    }

    std::lock_guard<std::mutex> lock(g_processMutex);
    if (g_child > 0) {
        int previousStatus = 0;
        const pid_t previous = waitpid(g_child, &previousStatus, WNOHANG);
        if (previous == 0) return -EBUSY;
        if (previous == g_child || (previous < 0 && errno == ECHILD)) {
            g_child = -1;
        } else if (previous < 0) {
            const int error = errno;
            logErrno("waitpid", error);
            return -error;
        }
    }

    const pid_t child = fork();
    if (child < 0) {
        const int error = errno;
        logErrno("fork", error);
        return -error;
    }

    if (child == 0) {
        // Keep the post-fork child path async-signal-safe until execve().
        if (setsid() < 0) _exit(120);
        if (chdir(workingDirectory.c_str()) != 0) _exit(121);
        execve(box64.c_str(), arguments.data(), environmentPointers.data());
        _exit(127);
    }

    g_child = child;
    return static_cast<jint>(child);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nsunr_runtime_MainActivity_00024NativeBridge_stopRuntime(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(g_processMutex);
    if (g_child <= 0) return;

    const pid_t child = g_child;
    if (kill(-child, SIGTERM) != 0 && errno != ESRCH) {
        logErrno("SIGTERM", errno);
    }

    for (int attempt = 0; attempt < 20; ++attempt) {
        int status = 0;
        const pid_t result = waitpid(child, &status, WNOHANG);
        if (result == child || (result < 0 && errno == ECHILD)) {
            g_child = -1;
            return;
        }
        if (result < 0 && errno != EINTR) {
            logErrno("waitpid", errno);
            g_child = -1;
            return;
        }
        usleep(50000);
    }

    if (kill(-child, SIGKILL) != 0 && errno != ESRCH) {
        logErrno("SIGKILL", errno);
    }
    while (waitpid(child, nullptr, 0) < 0 && errno == EINTR) {}
    g_child = -1;
}
