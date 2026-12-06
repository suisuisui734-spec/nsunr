#include <jni.h>
#include <android/log.h>
#include <cerrno>
#include <csignal>
#include <cstring>
#include <sched.h>
#include <cstdlib>
#include <string>
#include <sys/resource.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

namespace {
constexpr const char* kTag = "NSUNR";
pid_t g_child = -1;

void logError(const char* message) {
    __android_log_print(ANDROID_LOG_ERROR, kTag, "%s: %s", message, std::strerror(errno));
}
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nsunr_runtime_MainActivity_00024NativeBridge_startRuntime(
    JNIEnv* env, jclass, jstring rootPath, jstring gamePath) {
    if (g_child > 0) return -1;
    const char* rootChars = env->GetStringUTFChars(rootPath, nullptr);
    const char* gameChars = env->GetStringUTFChars(gamePath, nullptr);
    if (rootChars == nullptr || gameChars == nullptr) {
        if (rootChars) env->ReleaseStringUTFChars(rootPath, rootChars);
        if (gameChars) env->ReleaseStringUTFChars(gamePath, gameChars);
        return -2;
    }
    const std::string root(rootChars);
    const std::string game(gameChars);
    env->ReleaseStringUTFChars(rootPath, rootChars);
    env->ReleaseStringUTFChars(gamePath, gameChars);

    const pid_t child = fork();
    if (child < 0) { logError("fork"); return -errno; }
    if (child == 0) {
        if (setsid() < 0) _exit(120);
        const std::string box64 = root + "/bin/box64";
        const std::string wine = root + "/bin/wine64";
        const std::string prefix = root + "/wineprefix";
        const std::string libraryPath = root + "/lib:" + root + "/lib64";
        setenv("HOME", root.c_str(), 1);
        setenv("WINEPREFIX", prefix.c_str(), 1);
        setenv("WINELOADER", wine.c_str(), 1);
        setenv("WINESERVER", (root + "/bin/wineserver").c_str(), 1);
        setenv("BOX64_LD_LIBRARY_PATH", libraryPath.c_str(), 1);
        setenv("LD_LIBRARY_PATH", libraryPath.c_str(), 1);
        setenv("TMPDIR", (root + "/tmp").c_str(), 1);
        setenv("XDG_RUNTIME_DIR", (root + "/tmp").c_str(), 1);
        setenv("DISPLAY", ":0", 1);
        setenv("PULSE_SERVER", "127.0.0.1", 1);
        setenv("BOX64_DYNAREC_BIGBLOCK", "1", 1);
        setenv("BOX64_DYNAREC_SAFEFLAGS", "0", 1);
        setenv("BOX64_DYNAREC_FASTNAN", "1", 1);
        setenv("BOX64_DYNAREC_FASTROUND", "1", 1);
        setenv("BOX64_DYNAREC_STRONGMEM", "0", 1);
        setenv("BOX64_PREFER_WRAPPED", "1", 1);
        setenv("WINEDEBUG", "-all", 1);
        setenv("BOX64_LOG", "0", 1);
        setenv("BOX64_NOBANNER", "1", 1);
        setenv("DXVK_LOG_LEVEL", "none", 1);
        setenv("MESA_NO_ERROR", "1", 1);
        setenv("DXVK_FRAME_RATE", "30", 1);
        if (chdir((root + "/drive_c/game").c_str()) != 0) _exit(121);
        char* const argv[] = {const_cast<char*>(box64.c_str()), const_cast<char*>(wine.c_str()),
                              const_cast<char*>(game.c_str()), nullptr};
        execv(box64.c_str(), argv);
        _exit(127);
    }
    g_child = child;
    return static_cast<jint>(child);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nsunr_runtime_MainActivity_00024NativeBridge_stopRuntime(JNIEnv*, jclass) {
    if (g_child <= 0) return;
    kill(-g_child, SIGTERM);
    for (int i = 0; i < 20; ++i) {
        int status = 0;
        const pid_t result = waitpid(g_child, &status, WNOHANG);
        if (result == g_child || (result < 0 && errno == ECHILD)) { g_child = -1; return; }
        usleep(50000);
    }
    kill(-g_child, SIGKILL);
    waitpid(g_child, nullptr, 0);
    g_child = -1;
}
