/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

/**
 * When the app looks for controllers, which one it connects, and which of the eight virtual gamepads each gets. The
 * search costs battery and radio time (the same radio as the controllers in use), so it runs only when there is something to
 * find, and as gently as it can (mode). No Android types.
 */
final class PadSearch {
    /** QUIET: the radio listens for a tenth of the time, SYNC is noticed within about 5 s. */
    enum Mode { NONE, QUIET, NORMAL, FAST }
    static final int LOOK_MS = 120000, QUIET_MS = 900000;
    /** Android turns a search down by itself when it runs for long: after 10 minutes on new versions, 30 before, and after 5 on
     *  the tablet this was made for (its setting scan_timeout_millis = 300000). Begun anew before that. */
    static final int RENEW_MS = 240000;
    /** After the start a controller the start screen holds is taken over, for so long. */
    static final int ADOPT_MS = 20000;
    private static final int STARTS = 4, STARTS_MS = 32000;         /* Android refuses more than 5 starts in 30 s, silently */
    private long since;                                             /* 0 = never */
    private boolean asked;
    private final long[] starts = new long[STARTS];
    private int next;
    private String failed;                                          /* the controller whose connection failed last */
    private long failedAt;
    private int failures;

    /** something happened after which a controller of the book may be switched on: the start, the first picture of the game, a loss, the return to the app */
    void lookFor(long now) { since = now; }
    /** the user holds the search open (the controller screen), or closes it */
    void ask(boolean on) { asked = on; }
    boolean asked() { return asked; }
    /** Whether it still matters after the quarter of an hour depends on the last argument of mode: only then somebody has to find it out. */
    boolean late(long now) { return since == 0 || now - since >= QUIET_MS; }
    /**
     * missing = controllers of the book that are not connected; busy = one is being connected (only one at a time); others = one
     * is in use: nothing may disturb it; none = no controller at all is connected, and the user has not chosen touch
     */
    Mode mode(long now, int missing, boolean busy, boolean others, boolean none) {
        if (busy || full()) return Mode.NONE;
        if (asked) return Mode.FAST;
        if (missing == 0 || late(now) && !none) return Mode.NONE;
        return !others && since != 0 && now - since < LOOK_MS ? Mode.NORMAL : Mode.QUIET;
    }
    boolean mayStart(long now) {
        if (starts[next] != 0 && now - starts[next] < STARTS_MS) return false;
        starts[next] = now;
        next = (next + 1) % STARTS;
        return true;
    }
    /** An advert: connect it? A controller nobody added here is taken only while the user asks for one: it may be meant for a console next to us. */
    boolean take(int kind, boolean sync, boolean known) { return kind != PadProto.NONE && sync && (known || asked); }
    /**
     * Why an advert is not taken, in a few words for the log and the screen; null = it is taken. Without SYNC a controller calls
     * the console it belongs to and hangs up on everybody else (joycon2android: status 62), so nothing is tried then.
     */
    String refusal(int kind, boolean sync, boolean known) {
        if (kind == PadProto.NONE) return "not a controller this app knows";
        if (!sync) return "it calls its own console: SYNC is not held";
        if (!known && !asked) return "not added here, and the controller screen is closed";
        return null;
    }
    /** While a search runs with the screen open the whole air is listened to, as joycon2android does: a filter in the radio
     *  chip cannot miss what it never judges. Otherwise only adverts of Nintendo's company number wake the app, also with the screen off. */
    boolean unfiltered() { return asked; }
    /** The game has just started (or come back): a controller that is connected already, by the start screen, is taken over. */
    boolean adopts(long now) { return since != 0 && now - since < ADOPT_MS; }

    /* a connection that failed is tried again, a little later each time (2, 4, 8 s): the user is still holding SYNC */
    void failed(String who, long now) { failures = who.equals(failed) ? failures + 1 : 1; failed = who; failedAt = now; }
    void worked(String who) { if (who.equals(failed)) { failed = null; failures = 0; } }
    boolean mayTry(String who, long now) { return !who.equals(failed) || now - failedAt >= Math.min(8000, 1000 << Math.min(failures, 3)); }
    /** How long until Android takes another start of the search, 0 = now. */
    long startIn(long now) { return starts[next] == 0 ? 0 : Math.max(0, STARTS_MS - (now - starts[next])); }

    /* ---------------------------------------------------------------- the eight virtual gamepads */
    static final int PADS = 8;
    private final String[] holder = new String[PADS], before = new String[PADS];
    /** The gamepad for this controller: the one it had, else one nobody had, else any free one; -1 = all are in use. */
    int open(String who) {
        int s = -1;
        for (int i = 0; i < PADS; i++) if (who.equals(holder[i])) return i;
        for (int i = 0; i < PADS && s < 0; i++) if (holder[i] == null && who.equals(before[i])) s = i;
        for (int i = 0; i < PADS && s < 0; i++) if (holder[i] == null && before[i] == null) s = i;
        for (int i = 0; i < PADS && s < 0; i++) if (holder[i] == null) s = i;
        if (s >= 0) holder[s] = before[s] = who;
        return s;
    }
    void free(int slot) { if (slot >= 0 && slot < PADS) holder[slot] = null; }
    boolean full() { for (String h : holder) if (h == null) return false; return true; }
}
