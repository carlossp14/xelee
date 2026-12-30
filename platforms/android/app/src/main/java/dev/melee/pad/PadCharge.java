/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

/**
 * The charge of a controller the app holds over Bluetooth. Its reports carry a voltage and no percentage (PadProto, at 0x1f).
 * The table is measured, not calculated: github.com/JoeGeC/joycon2android (GPL-3.0), BatteryGauge.kt and docs/protocol.md "Battery",
 * a full discharge of two Joy-Con 2 in 26.6 h; a percentage is the share of the play time that is left. The GameCube controller
 * sends the same value in the same report, but nobody has published a discharge of one: PadHub logs the voltage, so that this can
 * be compared with a real one. No Android types (tools/pad_test).
 */
final class PadCharge {
    private static final int[] MV = {2390, 2804, 2921, 2997, 3050, 3090, 3116, 3127, 3132, 3135, 3152, 3178, 3196, 3212, 3242, 3279, 3345, 3423, 3503, 3592, 3685},
            PERCENT = {0, 1, 2, 3, 4, 5, 6, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 70, 80, 90, 100};
    static final int EVERY_MS = 250, WINDOW = 64, FIRST = 8;        /* a value counts for 16 s: a rumble pulls the voltage down for a moment; shown after 2 s */
    private static final int NOISE = 5, LOWEST_MV = 2000, HIGHEST_MV = 5000, AGAIN = 10;
    static final int LOW = 20, VERY_LOW = 10;

    /** -1 = no voltage of a battery */
    static int percent(int mv) {
        if (mv < LOWEST_MV || mv > HIGHEST_MV) return -1;
        if (mv <= MV[0]) return 0;
        for (int i = 1; i < MV.length; i++) if (mv < MV[i]) return PERCENT[i - 1] + ((mv - MV[i - 1]) * (PERCENT[i] - PERCENT[i - 1]) * 2 + MV[i] - MV[i - 1]) / (2 * (MV[i] - MV[i - 1]));
        return 100;
    }

    private final int[] last = new int[WINDOW], sorted = new int[WINDOW];
    private int n, at, told = 101;                                  /* told: the lowest mark that was already said */
    private long next;
    private volatile int shown = -1;
    /** What the screens show, -1 = not known (yet) */
    int shown() { return shown; }

    /** Called often. true: shown has changed. */
    boolean look(int mv, long now) {
        if (now < next || percent(mv) < 0) return false;
        next = now + EVERY_MS;
        last[at] = mv; at = (at + 1) % WINDOW; if (n < WINDOW) n++;
        if (n < FIRST) return false;
        int p = median(), was = shown;
        if (was < 0 || p < NOISE || Math.abs(p - was) >= NOISE) shown = p;
        return shown != was;
    }
    /** Playing: the charge has reached 20 or 10 %, each said once, and again after it was charged. The percentage, or -1. */
    int low() {
        if (n < WINDOW) return -1;                                  /* never from a short look */
        int p = median();
        if (told == VERY_LOW && p >= VERY_LOW + AGAIN) told = LOW;
        if (told == LOW && p >= LOW + AGAIN) told = 101;
        int mark = p <= VERY_LOW ? VERY_LOW : p <= LOW ? LOW : 101;
        if (mark >= told) return -1;
        told = mark;
        return shown = p;
    }
    /** Nothing was heard for a while (the other process has it): what is shown stays until there is something new. */
    void pause() { n = at = 0; }
    private int median() {
        System.arraycopy(last, 0, sorted, 0, n);
        java.util.Arrays.sort(sorted, 0, n);
        return percent(sorted[n / 2]);
    }
    /** ", battery 80 %"; nothing if it is not known */
    static String words(int percent) { return percent < 0 ? "" : ", battery " + percent + " %"; }
}
