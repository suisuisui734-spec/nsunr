#include <jni.h>
#include <android/log.h>

#include <cerrno>
#include <csignal>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <fcntl.h>
#include <sys/stat.h>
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
        "XDG_RUNTIME_DIR", "PATH",
        "WINEDEBUG", "BOX64_LOG", "BOX64_NOBANNER",
        "DXVK_LOG_LEVEL"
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
        {"PATH", root + "/bin:/system/bin:/system/xbin"},
        {"WINEDEBUG", "-all"},
        {"BOX64_LOG", "0"},
        {"BOX64_NOBANNER", "1"},
        {"DXVK_LOG_LEVEL", "none"}
    };

    values.reserve(values.size() + (sizeof(overrides) / sizeof(overrides[0])));
    for (const auto& item : overrides) {
        values.emplace_back(std::string(item.first) + "=" + item.second);
    }
    return values;
}

bool canonicalPath(const std::string& input, std::string* output) {
    if (input.empty() || output == nullptr) return false;
    char* resolved = realpath(input.c_str(), nullptr);
    if (resolved == nullptr) return false;
    output->assign(resolved);
    std::free(resolved);
    return true;
}

bool isWithin(const std::string& path, const std::string& root) {
    return path.size() > root.size() &&
           path.compare(0, root.size(), root) == 0 &&
           path[root.size()] == '/';
}

bool isDirectory(const std::string& path) {
    struct stat info {};
    return stat(path.c_str(), &info) == 0 && S_ISDIR(info.st_mode);
}

bool isExecutableFile(const std::string& path) {
    struct stat info {};
    return stat(path.c_str(), &info) == 0 &&
           S_ISREG(info.st_mode) && access(path.c_str(), X_OK) == 0;
}

int validateLaunchPaths(const std::string& requestedRoot,
                        const std::string& requestedGame,
                        std::string* root,
                        std::string* game,
                        std::string* box64,
                        std::string* wine,
                        std::string* workingDirectory) {
    if (!canonicalPath(requestedRoot, root) || !isDirectory(*root)) return EINVAL;

    std::string expectedGameRoot;
    if (!canonicalPath(*root + "/drive_c/game", &expectedGameRoot) ||
        !isDirectory(expectedGameRoot) || !isWithin(expectedGameRoot, *root)) {
        return ENOENT;
    }

    if (!canonicalPath(requestedGame, game) || !isWithin(*game, expectedGameRoot)) {
        return EACCES;
    }

    struct stat gameInfo {};
    if (stat(game->c_str(), &gameInfo) != 0) return errno;
    if (!S_ISREG(gameInfo.st_mode)) return EINVAL;

    if (!canonicalPath(*root + "/bin/box64", box64) ||
        !isWithin(*box64, *root) || !isExecutableFile(*box64)) {
        return ENOENT;
    }
    if (!canonicalPath(*root + "/bin/wine64", wine) ||
        !isWithin(*wine, *root) || !isExecutableFile(*wine)) {
        return ENOENT;
    }

    *workingDirectory = expectedGameRoot;
    return 0;
}

void childReportFailure(int fd, int error) {
    const int savedError = error > 0 ? error : EIO;
    const char* bytes = reinterpret_cast<const char*>(&savedError);
    size_t remaining = sizeof(savedError);
    while (remaining > 0) {
        const ssize_t written = write(fd, bytes, remaining);
        if (written > 0) {
            bytes += written;
            remaining -= static_cast<size_t>(written);
        } else if (written < 0 && errno == EINTR) {
            continue;
        } else {
            break;
        }
    }
    _exit(127);
}

int awaitExecHandshake(int fd, int* childError) {
    char* output = reinterpret_cast<char*>(childError);
    size_t received = 0;
    while (received < sizeof(*childError)) {
        const ssize_t count = read(fd, output + received, sizeof(*childError) - received);
        if (count == 0) {
            return received == 0 ? 0 : EIO; // EOF means execve closed O_CLOEXEC pipe.
        }
        if (count < 0) {
            if (errno == EINTR) continue;
            return errno;
        }
        received += static_cast<size_t>(count);
    }
    return *childError > 0 ? *childError : EIO;
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_nsunr_runtime_MainActivity_00024NativeBridge_startRuntime(
    JNIEnv* env, jclass, jstring rootPath, jstring gamePath) {
    if (rootPath == nullptr || gamePath == nullptr) return -EINVAL;

    const char* rootChars = env->GetStringUTFChars(rootPath, nullptr);
    if (rootChars == nullptr) return -ENOMEM;
    std::string requestedRoot(rootChars);
    env->ReleaseStringUTFChars(rootPath, rootChars);

    const char* gameChars = env->GetStringUTFChars(gamePath, nullptr);
    if (gameChars == nullptr) return -ENOMEM;
    std::string requestedGame(gameChars);
    env->ReleaseStringUTFChars(gamePath, gameChars);

    std::string root;
    std::string game;
    std::string box64;
    std::string wine;
    std::string workingDirectory;
    const int validationError = validateLaunchPaths(
        requestedRoot, requestedGame, &root, &game, &box64, &wine, &workingDirectory);
    if (validationError != 0) return -validationError;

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

    // Acquire the state lock before fork so start/stop cannot race the handshake.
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

    int handshake[2] = {-1, -1};
    if (pipe2(handshake, O_CLOEXEC) != 0) {
        const int error = errno;
        logErrno("pipe2", error);
        return -error;
    }

    const char* box64Path = box64.c_str();
    const char* workingDirectoryPath = workingDirectory.c_str();
    char* const* argv = arguments.data();
    char* const* envp = environmentPointers.data();

    const pid_t child = fork();
    if (child < 0) {
        const int error = errno;
        close(handshake[0]);
        close(handshake[1]);
        logErrno("fork", error);
        return -error;
    }

    if (child == 0) {
        close(handshake[0]);
        if (setsid() < 0) childReportFailure(handshake[1], errno);
        if (chdir(workingDirectoryPath) != 0) childReportFailure(handshake[1], errno);
        execve(box64Path, argv, envp);
        childReportFailure(handshake[1], errno);
    }

    close(handshake[1]);
    int childError = 0;
    const int handshakeError = awaitExecHandshake(handshake[0], &childError);
    close(handshake[0]);
    if (handshakeError != 0) {
        int status = 0;
        while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
        logErrno("runtime child setup/execve", handshakeError);
        return -handshakeError;
    }

    // EOF is observed only after execve succeeds; setsid has already succeeded.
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
