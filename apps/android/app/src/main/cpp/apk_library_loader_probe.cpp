#include <android/dlext.h>
#include <android/log.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <sys/types.h>
#include <unistd.h>

namespace {

constexpr char kLogTag[] = "NexoraApkLoadProbe";
constexpr char kDependencySoname[] = "libnexora_apk_loader_probe_dep.so";
constexpr char kProbeSoname[] = "libnexora_apk_loader_probe.so";
constexpr char kProbeSymbol[] = "nexora_apk_loader_probe_value";

void* loadStoredLibrary(int apkFd, const char* soname, off64_t offset, int dlopenFlags) {
    android_dlextinfo info{};
    info.flags = ANDROID_DLEXT_USE_LIBRARY_FD |
                 ANDROID_DLEXT_USE_LIBRARY_FD_OFFSET;
    info.library_fd = apkFd;
    info.library_fd_offset = offset;
    return android_dlopen_ext(soname, dlopenFlags, &info);
}

void logLinkerError(const char* phase) {
    const char* error = dlerror();
    __android_log_print(
        ANDROID_LOG_ERROR,
        kLogTag,
        "%s failed: %s",
        phase,
        error != nullptr ? error : "unknown dynamic-linker error"
    );
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_snowgemm_nexora_runtime_BedrockApkLibraryLoadProbe_load(
    JNIEnv* env,
    jclass,
    jstring apkPath,
    jlong dependencyOffset,
    jlong libraryOffset
) {
    if (apkPath == nullptr || dependencyOffset < 0 || libraryOffset < 0) {
        return -1;
    }

    const char* path = env->GetStringUTFChars(apkPath, nullptr);
    if (path == nullptr) {
        return -1;
    }

    const int apkFd = open(path, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(apkPath, path);
    if (apkFd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Could not open the APK file descriptor.");
        return -2;
    }

    dlerror();
    void* dependency = loadStoredLibrary(
        apkFd,
        kDependencySoname,
        static_cast<off64_t>(dependencyOffset),
        RTLD_NOW | RTLD_GLOBAL
    );
    if (dependency == nullptr) {
        logLinkerError("Loading the APK-resident dependency");
        close(apkFd);
        return -3;
    }

    dlerror();
    void* library = loadStoredLibrary(
        apkFd,
        kProbeSoname,
        static_cast<off64_t>(libraryOffset),
        RTLD_NOW | RTLD_LOCAL
    );
    if (library == nullptr) {
        logLinkerError("Loading the APK-resident probe");
        dlclose(dependency);
        close(apkFd);
        return -4;
    }

    dlerror();
    using ProbeFunction = int (*)();
    auto probe = reinterpret_cast<ProbeFunction>(dlsym(library, kProbeSymbol));
    const char* symbolError = dlerror();
    if (probe == nullptr || symbolError != nullptr) {
        __android_log_print(
            ANDROID_LOG_ERROR,
            kLogTag,
            "Could not resolve probe symbol: %s",
            symbolError != nullptr ? symbolError : "symbol unavailable"
        );
        dlclose(library);
        dlclose(dependency);
        close(apkFd);
        return -5;
    }

    const jlong result = static_cast<jlong>(probe());
    dlclose(library);
    dlclose(dependency);
    close(apkFd);
    return result;
}
