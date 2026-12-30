/* SPDX-License-Identifier: GPL-3.0-or-later */
/* The native side of the app's own controllers (pads.h). Java says what is
 * connected and pressed (PadNative.java) on a thread of its own; SDL gets it
 * as a virtual gamepad. Made from the same author's Android port of
 * Dusklight (src/dusk/pads.cpp). */
#include "pc/pads.h"

#include <SDL3/SDL.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdio>
#include <mutex>
#include <string>
#include <utility>

#if defined(__ANDROID__)
#include <jni.h>
#include <vector>
#ifdef AURORA_ENABLE_OPENXR
#include <aurora/xr.h>
#endif
#endif

namespace {

constexpr int kSlots = 8;    // PadSearch.PADS
constexpr int kButtons = 24; // the highest one PadProto uses is 23 (MISC4)
constexpr int kAxes = 6;
// A press and its release can arrive together (Bluetooth sends again what was
// lost): shown at least this long, a little more than one frame of the game.
constexpr Uint64 kShortestPressMs = 20;
// The game says when the motor stops. When it stands still it cannot.
constexpr Uint64 kGameStandsMs = 250;

struct Pad {
    int number = 0; // 0: closed
    int generation = 0;
    uint32_t buttons = 0;
    std::array<Sint16, kAxes> axes{0, 0, 0, 0, SDL_JOYSTICK_AXIS_MIN, SDL_JOYSTICK_AXIS_MIN};
    std::array<Uint64, kButtons> until{}; // a press is shown until then

    void rest() {
        buttons = 0;
        axes = {0, 0, 0, 0, SDL_JOYSTICK_AXIS_MIN, SDL_JOYSTICK_AXIS_MIN};
        until = {};
    }
};
struct Shared {
    std::mutex mutex; // SDL's joystick lock may be held when it is taken, never the other way round
    std::array<Pad, kSlots> pads;
    int status = PC_PADS_IDLE, battery = -1;
    std::string text;
};
// Never destroyed: reports still come in while the process ends.
Shared& shared() {
    static Shared* s = new Shared;
    return *s;
}

// What SDL has; the pumping thread only.
struct Attached {
    SDL_JoystickID id = 0;
    SDL_Joystick* joystick = nullptr;
    int generation = 0;
};
std::array<Attached, kSlots> s_attached;
std::atomic<uint32_t> s_changes{0}; // connected or gone
std::atomic<int> s_presses{0};
std::atomic<Uint64> s_pumped_at{0};
// SDL calls back with its own lock held: only noted here, Java fetches it.
std::array<std::atomic<uint32_t>, kSlots> s_rumble;
std::array<std::atomic<int>, kSlots> s_player; // from 1, 0 = none

bool valid(int slot) { return slot >= 0 && slot < kSlots; }

// SDL asks for the newest state here at each of its updates, whichever thread
// makes it (input_poll.c makes 1000 a second in a fight), with its joystick
// lock held.
void SDLCALL update(void* userdata) {
    const auto slot = static_cast<int>(reinterpret_cast<intptr_t>(userdata));
    SDL_Joystick* joystick = s_attached[slot].joystick;
    if (joystick == nullptr) {
        return; // being opened or closed
    }
    uint32_t buttons;
    std::array<Sint16, kAxes> axes;
    {
        auto& s = shared();
        const Uint64 now = SDL_GetTicks();
        std::lock_guard lock(s.mutex);
        const Pad& pad = s.pads[slot];
        buttons = pad.buttons;
        axes = pad.axes;
        for (int i = 0; i < kButtons; ++i) {
            if (now < pad.until[i]) {
                buttons |= 1u << i;
            }
        }
    }
    for (int i = 0; i < kButtons; ++i) {
        SDL_SetJoystickVirtualButton(joystick, i, (buttons >> i & 1) != 0);
    }
    for (int i = 0; i < kAxes; ++i) {
        SDL_SetJoystickVirtualAxis(joystick, i, axes[i]);
    }
}

void detach(int slot) {
    auto& a = s_attached[slot];
    SDL_LockJoysticks(); // no update in between
    SDL_Joystick* joystick = std::exchange(a.joystick, nullptr);
    SDL_UnlockJoysticks();
    if (joystick != nullptr) {
        SDL_CloseJoystick(joystick);
    }
    if (a.id != 0) {
        SDL_DetachVirtualJoystick(a.id);
    }
    a = {};
    s_rumble[slot] = 0;
    s_player[slot] = 0;
}

void attach(int slot, int number) {
    std::string name = "GameCube Controller (wireless)";
    if (number > 1) {
        name += " " + std::to_string(number);
    }
    SDL_VirtualJoystickDesc desc;
    SDL_INIT_INTERFACE(&desc);
    desc.type = SDL_JOYSTICK_TYPE_GAMEPAD;
    desc.vendor_id = 0x057e;
    desc.product_id = 0x2073; // SDL and aurora have a layout for it
    desc.naxes = kAxes;
    desc.nbuttons = kButtons;
    desc.name = name.c_str();
    desc.userdata = reinterpret_cast<void*>(static_cast<intptr_t>(slot));
    desc.Update = update;
    desc.SetPlayerIndex = [](void* slot, int player) {
        s_player[reinterpret_cast<intptr_t>(slot)] = player + 1;
    };
    desc.Rumble = [](void* slot, Uint16 low, Uint16 high) {
        // Aurora's 100% is 32767, this motor's is 65535.
        const auto full = [](Uint16 v) { return std::min<uint32_t>(v * 65535u / 32767u, 65535u); };
        s_rumble[reinterpret_cast<intptr_t>(slot)] = full(high) << 16 | full(low);
        return true;
    };
    auto& a = s_attached[slot];
    a.id = SDL_AttachVirtualJoystick(&desc);
    SDL_Joystick* joystick = a.id != 0 ? SDL_OpenJoystick(a.id) : nullptr;
    if (joystick == nullptr) {
        SDL_LogError(SDL_LOG_CATEGORY_INPUT, "Wireless controller: %s", SDL_GetError());
        detach(slot);
        return;
    }
    SDL_LockJoysticks();
    a.joystick = joystick;
    SDL_UnlockJoysticks();
}

} // namespace

extern "C" void pc_pads_pump(void) {
    static uint32_t seen = 0;
    s_pumped_at = SDL_GetTicks();
    const uint32_t changes = s_changes;
    if (changes == seen || !SDL_WasInit(SDL_INIT_JOYSTICK)) {
        return;
    }
    seen = changes;
    std::array<std::pair<int, int>, kSlots> now; // number, generation
    {
        auto& s = shared();
        std::lock_guard lock(s.mutex);
        for (int i = 0; i < kSlots; ++i) {
            now[i] = {s.pads[i].number, s.pads[i].generation};
        }
    }
    for (int i = 0; i < kSlots; ++i) {
        const auto [number, generation] = now[i];
        if (s_attached[i].generation == generation) {
            continue;
        }
        detach(i);
        if (number != 0) {
            attach(i, number);
        }
        s_attached[i].generation = generation; // also when it failed: tried once a connection
    }
}

extern "C" void pc_pads_press(void) { ++s_presses; }

extern "C" int pc_pads_status(char* text, size_t size, int* battery) {
    auto& s = shared();
    std::lock_guard lock(s.mutex);
    if (text != nullptr && size > 0) {
        std::snprintf(text, size, "%s", s.text.c_str());
    }
    if (battery != nullptr) {
        *battery = s.status == PC_PADS_CONNECTED ? s.battery : -1;
    }
    return s.status;
}

#if defined(__ANDROID__)
#define PAD_NATIVE(type, name) extern "C" JNIEXPORT type JNICALL Java_dev_melee_pad_PadNative_##name

PAD_NATIVE(void, open)(JNIEnv*, jclass, jint slot, jint number) {
    if (!valid(slot) || number < 1) {
        return;
    }
    auto& s = shared();
    std::lock_guard lock(s.mutex);
    Pad& pad = s.pads[slot];
    pad.number = number;
    ++pad.generation;
    pad.rest();
    ++s_changes;
}

PAD_NATIVE(void, close)(JNIEnv*, jclass, jint slot) {
    if (!valid(slot)) {
        return;
    }
    auto& s = shared();
    std::lock_guard lock(s.mutex);
    Pad& pad = s.pads[slot];
    if (pad.number != 0) {
        pad.number = 0;
        ++pad.generation;
        pad.rest(); // nothing stays held until the next pump takes the gamepad away
        ++s_changes;
    }
}

PAD_NATIVE(void, state)(JNIEnv*, jclass, jint slot, jint buttons, jint lx, jint ly, jint rx, jint ry, jint lt,
    jint rt) {
    if (!valid(slot)) {
        return;
    }
    const std::array<jint, kAxes> axes{lx, ly, rx, ry, lt, rt};
    const Uint64 until = SDL_GetTicks() + kShortestPressMs;
    auto& s = shared();
    std::lock_guard lock(s.mutex);
    Pad& pad = s.pads[slot];
    if (pad.number == 0) {
        return;
    }
    const uint32_t fresh = static_cast<uint32_t>(buttons) & ~pad.buttons;
    pad.buttons = static_cast<uint32_t>(buttons);
    for (int i = 0; i < kButtons; ++i) {
        if ((fresh >> i & 1) != 0) {
            pad.until[i] = until;
        }
    }
    for (int i = 0; i < kAxes; ++i) {
        pad.axes[i] = static_cast<Sint16>(std::clamp<int>(axes[i], SDL_JOYSTICK_AXIS_MIN, SDL_JOYSTICK_AXIS_MAX));
    }
}

/* Bits 0..15 rumble low, 16..31 rumble high, from 32 on the player (0 = none). */
PAD_NATIVE(jlong, out)(JNIEnv*, jclass, jint slot) {
    if (!valid(slot)) {
        return 0;
    }
    const Uint64 pumped_at = s_pumped_at; // read first: it may move on
    const uint32_t rumble = SDL_GetTicks() - pumped_at > kGameStandsMs ? 0 : s_rumble[slot].load();
    return static_cast<jlong>(static_cast<uint64_t>(s_player[slot].load()) << 32 | rumble);
}

PAD_NATIVE(jint, presses)(JNIEnv*, jclass) { return s_presses; }

PAD_NATIVE(void, status)(JNIEnv* env, jclass, jint status, jbyteArray utf8, jint battery) {
    std::string text(static_cast<size_t>(env->GetArrayLength(utf8)), '\0');
    env->GetByteArrayRegion(utf8, 0, static_cast<jsize>(text.size()), reinterpret_cast<jbyte*>(text.data()));
    auto& s = shared();
    std::lock_guard lock(s.mutex);
    s.status = status;
    s.text = std::move(text);
    s.battery = battery;
}

PAD_NATIVE(jboolean, sign)(JNIEnv* env, jclass, jint width, jint height, jbyteArray rgba, jfloat seconds) {
#ifdef AURORA_ENABLE_OPENXR
    if (width <= 0 || height <= 0 || width > 2048 || height > 2048 ||
        env->GetArrayLength(rgba) != width * height * 4 || !aurora_xr_active())
    {
        return JNI_FALSE;
    }
    std::vector<unsigned char> px(static_cast<size_t>(width) * height * 4);
    env->GetByteArrayRegion(rgba, 0, static_cast<jsize>(px.size()), reinterpret_cast<jbyte*>(px.data()));
    aurora_xr_show_sign(width, height, px.data(), seconds);
    return JNI_TRUE;
#else
    (void)env, (void)width, (void)height, (void)rgba, (void)seconds;
    return JNI_FALSE;
#endif
}
#endif
