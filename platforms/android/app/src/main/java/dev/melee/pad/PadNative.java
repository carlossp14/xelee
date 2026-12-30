/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

/** The game's side, src/pc/pads.cpp. In the start screen's process and in the game's, each with its own. */
final class PadNative {
    private PadNative() {}

    static native void open(int slot, int number);
    static native void close(int slot);
    /** buttons: bits by SDL_GamepadButton. Axes as SDL has them: down is positive, a trigger at rest is -32768. */
    static native void state(int slot, int buttons, int lx, int ly, int rx, int ry, int lt, int rt);
    /** What the game wants: bits 0..15 rumble low, 16..31 rumble high, from 32 on the player (0 = none). */
    static native long out(int slot);
    /** How often the start screen's button was pressed. */
    static native int presses();
    /** status: PadWire's. battery: in %, -1 = not known or no controller. */
    static native void status(int status, byte[] utf8, int battery);
    /** A small sign before the player's eyes, over the game: width x height, 4 bytes a pixel (red, green, blue, opacity). false: this process shows none. */
    static native boolean sign(int width, int height, byte[] rgba, float seconds);
}
