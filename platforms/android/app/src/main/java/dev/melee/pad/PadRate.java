/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

/** How often a controller reports, and the longest pause between two reports. No Android types (tools/pad_test). */
final class PadRate {
    private static final int WINDOW = 10000, LOOK = 3000, ASK_EVERY = 15000;
    private long from, last, lookFrom, asked;
    private int count, lookCount, best;
    private long gap;
    /* the last whole window */
    volatile int perSecond, longest;

    synchronized void report(long now) {
        if (from == 0) { from = lookFrom = last = now; return; }
        count++; lookCount++;
        if (now - last > gap) gap = now - last;
        last = now;
    }
    /** Every 10 s once: true, and perSecond / longest are new. A pause that is still going on counts. */
    synchronized boolean window(long now) {
        if (from == 0 || now - from < WINDOW) return false;
        perSecond = (int) (count * 1000L / (now - from));
        longest = (int) Math.max(gap, now - last);
        from = now; count = 0; gap = 0;
        return true;
    }
    /** The rate is low, or fell well below what this controller had: time to ask for the short interval again. */
    synchronized boolean askAgain(long now) {
        if (lookFrom == 0 || now - lookFrom < LOOK) return false;
        int r = (int) (lookCount * 1000L / (now - lookFrom));
        lookFrom = now; lookCount = 0;
        if (r > best) best = r;
        if (r >= 55 && r * 10 >= best * 7 || asked != 0 && now - asked < ASK_EVERY) return false;
        asked = now;
        return true;
    }
}
