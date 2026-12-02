#include <android/log.h>
#include <android/native_window.h>
#include <game-activity/native_app_glue/android_native_app_glue.h>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <mutex>
#include <string>

namespace {

constexpr char kLogTag[] = "NexoraRuntimeHost";
constexpr int kFrameWaitMs = 33;
constexpr uint32_t kBackground = 0xFF1D1510;
constexpr uint32_t kPanel = 0xFF2B2118;
constexpr uint32_t kMuted = 0xFF524538;
constexpr uint32_t kAccent = 0xFF75C9FF;
constexpr uint32_t kSurface = 0xFF443529;

std::mutex gStorageMutex;
std::string gInstanceRoot;
std::string gGameDataPath;
std::string gInstanceId;

struct RuntimeState {
    android_app* app = nullptr;
    bool resumed = false;
    bool focused = false;
    uint64_t frames = 0;
    uint64_t touchEvents = 0;
    uint64_t keyEvents = 0;
    int32_t lastKeyCode = 0;
    int32_t width = 0;
    int32_t height = 0;
    float lastTouchX = -1.0F;
    float lastTouchY = -1.0F;
    const char* phase = "starting";
};

uint32_t rgba(uint8_t red, uint8_t green, uint8_t blue) {
    return 0xFF000000U |
           (static_cast<uint32_t>(blue) << 16U) |
           (static_cast<uint32_t>(green) << 8U) |
           static_cast<uint32_t>(red);
}

void fillRect(
    ANativeWindow_Buffer& buffer,
    int left,
    int top,
    int right,
    int bottom,
    uint32_t color
) {
    const int width = buffer.width;
    const int height = buffer.height;
    left = std::clamp(left, 0, width);
    right = std::clamp(right, 0, width);
    top = std::clamp(top, 0, height);
    bottom = std::clamp(bottom, 0, height);

    if (left >= right || top >= bottom) return;

    auto* pixels = static_cast<uint32_t*>(buffer.bits);
    for (int y = top; y < bottom; ++y) {
        auto* row = pixels + (y * buffer.stride);
        std::fill(row + left, row + right, color);
    }
}

void writeSession(const RuntimeState& state) {
    std::string root;
    std::string dataPath;
    std::string instanceId;
    {
        std::lock_guard<std::mutex> lock(gStorageMutex);
        root = gInstanceRoot;
        dataPath = gGameDataPath;
        instanceId = gInstanceId;
    }

    if (root.empty()) return;

    const std::string filePath = root + "/logs/runtime-session.json";
    std::ofstream output(filePath, std::ios::out | std::ios::trunc);
    if (!output.is_open()) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Unable to write runtime session in instance storage.");
        return;
    }

    output
        << "{\"schemaVersion\":1"
        << ",\"instanceId\":\"" << instanceId << "\""
        << ",\"phase\":\"" << state.phase << "\""
        << ",\"gameDataPath\":\"" << dataPath << "\""
        << ",\"surfaceWidth\":" << state.width
        << ",\"surfaceHeight\":" << state.height
        << ",\"frames\":" << state.frames
        << ",\"touchEvents\":" << state.touchEvents
        << ",\"keyEvents\":" << state.keyEvents
        << ",\"lastKeyCode\":" << state.lastKeyCode
        << ",\"focused\":" << (state.focused ? "true" : "false")
        << ",\"resumed\":" << (state.resumed ? "true" : "false")
        << "}\n";
}

void handleAppCommand(android_app* app, int32_t command) {
    auto* state = static_cast<RuntimeState*>(app->userData);
    if (state == nullptr) return;

    switch (command) {
        case APP_CMD_INIT_WINDOW:
            if (app->window != nullptr) {
                ANativeWindow_setBuffersGeometry(
                    app->window,
                    0,
                    0,
                    WINDOW_FORMAT_RGBA_8888
                );
                state->width = ANativeWindow_getWidth(app->window);
                state->height = ANativeWindow_getHeight(app->window);
                state->phase = "surface-ready";
                __android_log_print(ANDROID_LOG_INFO, kLogTag, "Native surface ready: %dx%d", state->width, state->height);
            }
            break;
        case APP_CMD_TERM_WINDOW:
            state->width = 0;
            state->height = 0;
            state->phase = "surface-stopped";
            break;
        case APP_CMD_RESUME:
        case APP_CMD_START:
            state->resumed = true;
            state->phase = app->window == nullptr ? "resumed" : "running";
            break;
        case APP_CMD_PAUSE:
        case APP_CMD_STOP:
            state->resumed = false;
            state->phase = "paused";
            break;
        case APP_CMD_GAINED_FOCUS:
            state->focused = true;
            break;
        case APP_CMD_LOST_FOCUS:
            state->focused = false;
            break;
        case APP_CMD_DESTROY:
            state->phase = "stopping";
            break;
        default:
            break;
    }
    writeSession(*state);
}

bool drawFrame(RuntimeState& state) {
    if (state.app->window == nullptr) return false;

    ANativeWindow_Buffer buffer{};
    if (ANativeWindow_lock(state.app->window, &buffer, nullptr) != 0) {
        return false;
    }

    state.width = buffer.width;
    state.height = buffer.height;
    if (buffer.format == WINDOW_FORMAT_RGBA_8888 ||
        buffer.format == WINDOW_FORMAT_RGBX_8888) {
        fillRect(buffer, 0, 0, buffer.width, buffer.height, kBackground);

        const int margin = std::max(18, buffer.width / 28);
        const int top = std::max(28, buffer.height / 10);
        const int panelRight = buffer.width - margin;
        const int panelBottom = buffer.height - margin;

        fillRect(buffer, margin, top, panelRight, panelBottom, kPanel);
        fillRect(buffer, margin, top, panelRight, top + 5, kAccent);

        const int contentLeft = margin * 2;
        const int contentRight = buffer.width - margin * 2;
        const int contentWidth = std::max(1, contentRight - contentLeft);
        const int rowHeight = std::max(8, buffer.height / 48);
        const int firstRow = top + std::max(48, buffer.height / 5);

        fillRect(buffer, contentLeft, firstRow, contentRight, firstRow + rowHeight, kMuted);
        fillRect(
            buffer,
            contentLeft,
            firstRow,
            contentLeft + std::max(1, contentWidth / 5),
            firstRow + rowHeight,
            kAccent
        );

        const int secondRow = firstRow + rowHeight * 3;
        fillRect(buffer, contentLeft, secondRow, contentRight, secondRow + rowHeight, kMuted);
        const int touchWidth = static_cast<int>(state.touchEvents % 100U) * contentWidth / 100;
        fillRect(
            buffer,
            contentLeft,
            secondRow,
            contentLeft + touchWidth,
            secondRow + rowHeight,
            rgba(112, 166, 129)
        );

        const int thirdRow = secondRow + rowHeight * 3;
        fillRect(buffer, contentLeft, thirdRow, contentRight, thirdRow + rowHeight, kMuted);
        const int keyWidth = static_cast<int>(state.keyEvents % 100U) * contentWidth / 100;
        fillRect(
            buffer,
            contentLeft,
            thirdRow,
            contentLeft + keyWidth,
            thirdRow + rowHeight,
            rgba(229, 171, 91)
        );

        if (state.lastTouchX >= 0.0F && state.lastTouchY >= 0.0F) {
            const int x = static_cast<int>(state.lastTouchX);
            const int y = static_cast<int>(state.lastTouchY);
            const int radius = std::max(6, buffer.width / 90);
            fillRect(buffer, x - radius, y - 2, x + radius, y + 2, kAccent);
            fillRect(buffer, x - 2, y - radius, x + 2, y + radius, kAccent);
        }

        const int footer = buffer.height - margin * 2;
        fillRect(buffer, contentLeft, footer, contentRight, footer + 3, kSurface);
    }

    ANativeWindow_unlockAndPost(state.app->window);
    return true;
}

void processInput(RuntimeState& state) {
    android_input_buffer* input = android_app_swap_input_buffers(state.app);
    if (input == nullptr) return;

    for (uint64_t index = 0; index < input->motionEventsCount; ++index) {
        const GameActivityMotionEvent& event = input->motionEvents[index];
        if (event.pointerCount > 0) {
            const GameActivityPointerAxes& pointer = event.pointers[0];
            state.lastTouchX = GameActivityPointerAxes_getAxisValue(
                &pointer,
                AMOTION_EVENT_AXIS_X
            );
            state.lastTouchY = GameActivityPointerAxes_getAxisValue(
                &pointer,
                AMOTION_EVENT_AXIS_Y
            );
        }
        ++state.touchEvents;
    }

    for (uint64_t index = 0; index < input->keyEventsCount; ++index) {
        state.lastKeyCode = input->keyEvents[index].keyCode;
        ++state.keyEvents;
    }

    android_app_clear_motion_events(input);
    android_app_clear_key_events(input);
}

void copyJavaString(JNIEnv* env, jstring value, std::string& destination) {
    if (value == nullptr) {
        destination.clear();
        return;
    }

    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        destination.clear();
        return;
    }
    destination.assign(chars);
    env->ReleaseStringUTFChars(value, chars);
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_snowgemm_nexora_runtime_BedrockRuntimeActivity_nativeSetInstanceStorage(
    JNIEnv* env,
    jobject /* activity */,
    jstring instanceRootPath,
    jstring gameDataPath,
    jstring instanceId
) {
    std::lock_guard<std::mutex> lock(gStorageMutex);
    copyJavaString(env, instanceRootPath, gInstanceRoot);
    copyJavaString(env, gameDataPath, gGameDataPath);
    copyJavaString(env, instanceId, gInstanceId);
}

extern "C" __attribute__((visibility("default"))) void android_main(android_app* app) {
    RuntimeState state;
    state.app = app;
    state.phase = "native-started";
    app->userData = &state;
    app->onAppCmd = handleAppCommand;

    // Let GameActivity deliver events through its input buffer for all devices.
    android_app_set_key_event_filter(app, nullptr);
    android_app_set_motion_event_filter(app, nullptr);

    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Runtime feasibility host started.");
    writeSession(state);

    while (app->destroyRequested == 0) {
        int events = 0;
        android_poll_source* source = nullptr;
        const int timeout = state.resumed && app->window != nullptr ? kFrameWaitMs : -1;
        const int result = ALooper_pollOnce(
            timeout,
            nullptr,
            &events,
            reinterpret_cast<void**>(&source)
        );

        if (result >= 0 && source != nullptr) {
            source->process(app, source);
        }

        if (app->destroyRequested != 0) break;

        processInput(state);

        if (state.resumed && app->window != nullptr && drawFrame(state)) {
            ++state.frames;
            if (state.frames % 60U == 0U) {
                state.phase = state.focused ? "running" : "running-unfocused";
                writeSession(state);
            }
        }
    }

    state.phase = "stopped";
    writeSession(state);
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Runtime host stopped. frames=%llu touch=%llu key=%llu",
        static_cast<unsigned long long>(state.frames),
        static_cast<unsigned long long>(state.touchEvents),
        static_cast<unsigned long long>(state.keyEvents)
    );
    app->userData = nullptr;
}
