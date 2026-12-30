/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

/** The played native side: what the real one (src/pc/pads.cpp) would have. Each played process has its own. */
final class PadNative {
    static final int[] number = new int[8], buttons = new int[8], reports = new int[8];
    static final long[] wants = new long[8];
    static volatile int pressed, status = -1, battery = -1;
    static volatile String text = "", sign = "";
    static synchronized void open(int s, int n) { number[s] = n; buttons[s] = 0; }
    static synchronized void close(int s) { number[s] = 0; buttons[s] = 0; wants[s] = 0; }
    static synchronized void state(int s, int b, int lx, int ly, int rx, int ry, int lt, int rt) { if (number[s] == 0) return; buttons[s] = b; reports[s]++; }
    static synchronized long out(int s) { return wants[s]; }
    static int presses() { return pressed; }
    static void status(int s, byte[] t, int b) { text = new String(t, java.nio.charset.StandardCharsets.UTF_8); battery = b; status = s; }
    static synchronized int open() { int n = 0; for (int x : number) if (x != 0) n++; return n; }
}
/** The played headset: shows every sign. */
final class PadSign { static boolean show(String text) { PadNative.sign = text; android.util.Log.line("SIGN", text); return true; } }
