/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

/**
 * One direct connection to a Switch 2 era controller, from "connected" to "it sends input", step by step: one
 * operation at a time (Android's Bluetooth takes no more), each with a time limit. No Android types: PadBle does what
 * it asks for (Io) and tells it what happened; tools/pad_test plays the controller.
 *
 * It never pairs. Android's createBond makes these controllers hang up, and their own pairing command (0x15) would make them
 * forget the Switch 2 they belong to.
 */
final class PadLink {
    interface Io {
        /** each: false = not taken now, the link asks again */
        boolean mtu(int bytes);
        boolean discover();
        boolean subscribe(String characteristic);
        /** the controller has this channel; false: subscribe will never work */
        boolean can(String characteristic);
        boolean command(byte[] data);
        boolean rumble(byte[] data, int length);
        /** a short interval between two reports, and the faster radio mode if both sides have it */
        void fast();
        /** the reports are wanted (true) or not: while the app is not on the screen nothing may be sent to it. The connection stays */
        void listen(boolean on);
        /** hang up */
        void close();
    }
    interface Listener {
        void ready(PadLink l);
        /** once, whatever the reason; every button is already released */
        void lost(PadLink l, String why);
        /** a step of the start, for the log: where it stops is what the next try has to tell. Never an address or a serial number */
        void note(PadLink l, String what);
    }
    /* Over Bluetooth the input is switched on before anything is asked (joycon2android does the same; ndeadly: the reports
     * start with that subscription alone): a command that is lost or never answered then costs time, not the controller */
    private enum Step { CONNECT, MTU, DISCOVER, HEAR, INPUT, CAL_FIRST, CAL_SECOND, CAL_TRIGGERS, CAL_USER, IDENTITY, MASK, ENABLE, LIGHTS, START, FIRST_REPORT, READY, CLOSED }

    static final int MTU = 247;
    private static final int COMMAND_MS = 500, SLOW_MS = 5000, TRIES = 3, SETUP_MS = 20000, SILENCE_MS = 400, GONE_MS = 7000, HEAR_MS = 3000, RUMBLE_MS = 16, MTU_MS = 2000;

    /* USB only, the rest of SDL's start-up order. The last one is "start sending", with no console's address (all ones) */
    private static final int[][] USB_START = {{0x07, 0x01}, {0x11, 0x01}, {0x01, 0x0c}, {0x01, 0x01}, {0x08, 0x02, 1, 0, 0, 0}, {0x03, 0x0a, 5, 0, 0, 0},
            {0x03, 0x0d, 1, 0, 255, 255, 255, 255, 255, 255}};

    final boolean ble;
    final PadProto.Decoder decoder;
    final PadProto.State state = new PadProto.State();
    final PadRate rate = new PadRate();
    private final Io io;
    private final Listener listener;
    private Step step = Step.CONNECT;
    private boolean asked = true;                                   /* the step's operation is under way */
    private int tries, start;
    private long since, begun, stepAt, lastReport, lastRumble;
    private String serial;
    private byte[] sent;                                            /* the command that waits for its answer */
    private boolean mute;                                           /* it answers no commands */
    /* The third byte of a flash read over Bluetooth: joycon2android sends 0 and says that 1 "gets no reply"; BlueRetro and
     * ndeadly have 1. joycon2android is the one that is known to work with the very controller this was made for, so 0 is
     * tried first and 1 when it stays unanswered: the wrong guess costs 1.5 s once. By cable it is 0 */
    private boolean third, swapped;                                 /* the byte is 1; the other one was tried */
    private boolean paused, played;
    private long lastTick, quiet;                                   /* how long nothing came, as far as somebody was here to see it */
    private int player = -1, lit = -2, low, high, reports;
    private String asking;                                          /* the command under way, for the log */
    private boolean rumbling;
    private final PadProto.Rumble rumble = new PadProto.Rumble();
    private final byte[] packet = new byte[64];

    PadLink(int kind, boolean ble, Io io, Listener listener, long now) {
        this.ble = ble; this.io = io; this.listener = listener;
        decoder = new PadProto.Decoder(kind);
        since = begun = now;
    }
    synchronized boolean isReady() { return step == Step.READY; }
    synchronized boolean isClosed() { return step == Step.CLOSED; }
    synchronized boolean isPaused() { return paused; }
    synchronized int kind() { return decoder.kind; }
    synchronized int player() { return player; }
    /** it was ready once */
    synchronized boolean played() { return played; }
    /** known when it is ready; null = it said none */
    synchronized String serial() { return serial; }
    /** how long ago the last report came */
    synchronized long age(long now) { return now - lastReport; }

    /* ---------------------------------------------------------------- what happened */
    synchronized void connected(long now) {
        if (step != Step.CONNECT) return;
        say("connected after " + (now - begun) + " ms");
        begun = now;
        go(ble ? Step.MTU : Step.CAL_FIRST, now);
    }
    /** Whatever was granted: with too little the reports only lack the analog triggers (the click at their end still counts). */
    synchronized void gotMtu(int bytes, boolean ok, long now) {
        if (step == Step.CLOSED) return;
        say("MTU " + bytes + (ok ? "" : ", refused") + (bytes < 66 ? ": too small for the analog triggers" : ""));
        if (step == Step.MTU) go(Step.DISCOVER, now);
    }
    /** side = the kind that its rumble characteristic shows, NONE = not one of these controllers */
    synchronized void gotServices(int side, long now) {
        if (step != Step.DISCOVER) return;
        if (side == PadProto.NONE) { lose("it is not a controller this app knows"); return; }
        decoder.kind = side;
        go(Step.HEAR, now);
    }
    synchronized void subscribed(String characteristic, boolean ok, long now) {
        if (step == Step.HEAR && PadProto.REPLY.equals(characteristic)) { say("answers " + (ok ? "switched on" : "refused: it plays without its own calibration")); mute = !ok; go(Step.INPUT, now); }
        else if (step == Step.INPUT && PadProto.INPUT.equals(characteristic)) {
            say("input " + (ok ? "switched on" : "refused"));
            if (ok) go(Step.CAL_FIRST, now);
            else if (++tries < TRIES) { asked = false; since = now; }
            else lose("it refuses to send its input");
        }
    }
    synchronized void reply(byte[] r, int n, long now) {
        if (sent == null || !PadProto.isReply(r, n, sent[0] & 255, sent[3] & 255)) return;
        int at;
        switch (step) {
            case CAL_FIRST:
                if ((at = PadProto.flashData(r, n, PadProto.CAL_FIRST, PadProto.CAL_LEN)) < 0) return;
                decoder.first.parse(r, at);
                break;
            case CAL_SECOND:
                if ((at = PadProto.flashData(r, n, PadProto.CAL_SECOND, PadProto.CAL_LEN)) < 0) return;
                decoder.second.parse(r, at);
                break;
            case CAL_TRIGGERS:
                if ((at = PadProto.flashData(r, n, PadProto.CAL_TRIGGERS, 2)) < 0) return;
                decoder.triggers(r, at);
                break;
            case CAL_USER:
                if ((at = PadProto.flashData(r, n, PadProto.CAL_USER, PadProto.USER_LEN)) < 0) return;
                decoder.user(r, at);
                break;
            case IDENTITY:
                if ((at = PadProto.flashData(r, n, PadProto.IDENTITY, PadProto.IDENTITY_LEN)) < 0) return;
                serial = PadProto.serial(r, at);
                break;
            default: break;
        }
        say(asking + " answered after " + (now - since) + " ms: " + PadProto.hex(r, 0, 8)      /* the header only: the data can be its serial number */
                + (step == Step.CAL_FIRST || step == Step.CAL_SECOND || step == Step.CAL_TRIGGERS ? ", " + PadProto.hex(r, 16, PadProto.CAL_LEN) : ""));
        mute = swapped = false;
        next(now);
    }
    /** true: the state is new and goes to the game. On the path of every report: nothing is allocated here. */
    synchronized boolean report(byte[] b, int at, int n, long now) {
        if (step == Step.CLOSED || step == Step.CONNECT || paused || !decoder.decode(b, at, n, state)) return false;
        rate.report(now);
        lastReport = now;
        quiet = 0;
        if (reports++ == 0) say("first report after " + (now - begun) + " ms, " + n + " bytes: " + PadProto.hex(b, at, n));
        if (step == Step.FIRST_REPORT) ready();
        return step == Step.READY;
    }
    private void ready() {
        step = Step.READY; played = true;
        say("ready after " + (lastReport - begun) + " ms" + (decoder.first.read ? "" : ", without its own stick calibration") + (mute ? ", it answered no command" : ""));
        if (ble) io.fast();                                         /* only now: joycon2android saw a write lost right after such a request */
        listener.ready(this);
    }
    /** For the screen: how far the start has come. */
    synchronized String stage() {
        switch (step) {
            case CONNECT: return "Connecting";
            case MTU: case DISCOVER: case HEAR: case INPUT: return "Connected, asking what it can do";
            case FIRST_REPORT: return "Waiting for its first input";
            case READY: return "Ready";
            case CLOSED: return "Closed";
            default: return "Reading its settings";
        }
    }
    /** The connection is gone (any reason, any moment). */
    synchronized void dropped(String why) { lose(why); }
    /** We hang up. The listener is not told. */
    synchronized void close() {
        if (step == Step.CLOSED) return;
        step = Step.CLOSED;
        state.rest();
        io.close();
    }

    /* ---------------------------------------------------------------- what is wanted */
    /** The other process has set the light while it took the controller too: ours again. */
    synchronized void relight() { lit = -2; }
    synchronized void want(int player, int low, int high) { this.player = player; this.low = low; this.high = high; }

    /**
     * The app has left the screen (true) or is back. While it is away Android may put the process to sleep, and a sleeping
     * process that is sent 100 reports a second is killed for it: so the reports are switched off here, on the tablet's side.
     * The controller stays connected; everything is released. true: the state was changed.
     */
    synchronized boolean pause(boolean on, long now) {
        if (step != Step.READY || paused == on) return false;
        paused = on;
        say(on ? "the app is not on the screen: its reports are not listened to" : "back on the screen: listening again");
        io.listen(!on);
        lastReport = now; quiet = 0;
        if (!on) { lit = -2; rumbling = true; }                    /* the other process had it meanwhile (2026-12-28): its light, and a motor that a crash left running */
        if (!on || state.resting()) return false;
        state.rest();
        return true;
    }
    /** About every 15 ms. true: the state was changed (let go) here. */
    synchronized boolean tick(long now) {
        if (step == Step.CLOSED) return false;
        if (paused && step == Step.READY) { lastTick = now; quiet = 0; return false; }
        /* a tablet that slept, or an app that Android had stopped, says nothing about the controller: a long gap between two of
         * these calls is not counted */
        quiet += Math.min(Math.max(now - lastTick, 0), 100);
        lastTick = now;
        if (step != Step.READY) { quiet = 0; setup(now); return false; }
        /* no report for that long: it is gone, although Bluetooth has not noticed. Its place is free again, and SYNC can connect it */
        if (quiet > GONE_MS) { lose("it went silent"); return false; }
        if (lit != player) { if (io.command(PadProto.lights(ble, player))) lit = player; }
        else rumble(now);
        if (ble && rate.askAgain(now)) io.fast();
        /* these controllers send all the time, also when they lie still. When nothing comes, nobody can tell what is pressed: let go,
         * long before the connection itself is given up (GONE_MS) */
        if (now - lastReport <= SILENCE_MS || state.resting()) return false;
        state.rest();
        return true;
    }
    /** Before the end: another app may hold the controller too, and it goes on rumbling. true: give the packet a moment, and ask again. */
    synchronized boolean still(long now) {
        if (step != Step.READY || !rumbling) return false;
        low = high = 0; lastRumble = now - RUMBLE_MS;
        rumble(now);
        return true;
    }
    private void rumble(long now) {
        boolean on = low > 0 || high > 0;
        if (!on && !rumbling || now - lastRumble < RUMBLE_MS) return;
        int n = rumble.packet(decoder.kind, ble, low, high, packet);
        if (!io.rumble(packet, n)) { if (!rumbling) rumble.again(); }
        else { lastRumble = now; rumbling = on; }      /* the packet that stops it is sent until it is taken */
    }

    /* ---------------------------------------------------------------- the steps */
    private void setup(long now) {
        if (now - begun > SETUP_MS) { lose("it did not finish starting up"); return; }
        if (asked) {
            if (step == Step.MTU && now - since >= MTU_MS) { say("MTU: no answer, going on"); next(now); return; }      /* a connection another client already has says nothing */
            if (now - since < (sent != null ? COMMAND_MS : SLOW_MS)) return;
            if (sent != null) say(asking + " not answered (try " + (tries + 1) + (ble && sent[0] == 2 ? ", third byte " + (third ? 1 : 0) : "") + ")");
            if (step != Step.CONNECT && step != Step.DISCOVER && !mute && ++tries < TRIES) asked = false;
            /* the first command of all, never answered: the other byte, with all its tries (one lost write must not end the calibration) */
            else if (ble && step == Step.CAL_FIRST && sent != null && !mute && !swapped) { swapped = true; third = true; tries = 0; asked = false; }
            else switch (step) {
                case CONNECT: lose("no connection"); return;
                case DISCOVER: lose("it does not say what it can do"); return;
                case INPUT: case FIRST_REPORT: lose("it sends no input"); return;
                default:                                            /* what it can do without is left out */
                    if (sent != null) mute = true;
                    if (step == Step.CAL_FIRST) third = false;      /* neither was answered: the first choice */
                    next(now);
                    return;
            }
        }
        else if (step == Step.HEAR && now - stepAt > HEAR_MS) { next(now); return; }      /* Android will not take it: without answers, then */
        ask(now);                                                   /* also: not taken before, the start as a whole has its limit */
    }
    private void go(Step s, long now) { step = s; stepAt = now; asked = false; tries = 0; ask(now); }
    private void next(long now) {
        boolean two = decoder.kind == PadProto.GAMECUBE || decoder.kind == PadProto.PRO2;
        switch (step) {
            case MTU: go(Step.DISCOVER, now); break;
            case HEAR: mute = true; go(Step.INPUT, now); break;
            case CAL_FIRST: go(two ? Step.CAL_SECOND : Step.CAL_USER, now); break;
            case CAL_SECOND: go(decoder.kind == PadProto.GAMECUBE ? Step.CAL_TRIGGERS : Step.CAL_USER, now); break;
            case CAL_TRIGGERS: go(Step.CAL_USER, now); break;
            case CAL_USER: go(Step.IDENTITY, now); break;
            case IDENTITY: go(Step.MASK, now); break;
            case MASK: go(Step.ENABLE, now); break;
            case ENABLE: go(Step.LIGHTS, now); break;
            case LIGHTS: go(ble ? Step.FIRST_REPORT : Step.START, now); break;
            case START: go(++start < USB_START.length ? Step.START : Step.FIRST_REPORT, now); break;
            default: break;
        }
    }
    private void ask(long now) {
        sent = null;
        since = now;
        switch (step) {
            case CONNECT: asked = true; break;
            case FIRST_REPORT: asked = true; if (reports > 0) ready(); break;
            case MTU: asked = io.mtu(MTU); break;
            case DISCOVER: asked = io.discover(); break;
            case HEAR:
                if (!io.can(PadProto.REPLY)) { next(now); return; }      /* it answers nothing: it plays all the same */
                asked = io.subscribe(PadProto.REPLY);
                break;
            case INPUT:
                if (!io.can(PadProto.INPUT)) { lose("it has no channel for its input"); return; }
                asked = io.subscribe(PadProto.INPUT);
                break;
            case CAL_FIRST: send("left stick calibration", PadProto.readFlash(third, PadProto.CAL_FIRST, PadProto.CAL_LEN)); break;
            case CAL_SECOND: send("right stick calibration", PadProto.readFlash(third, PadProto.CAL_SECOND, PadProto.CAL_LEN)); break;
            case CAL_TRIGGERS: send("trigger calibration", PadProto.readFlash(third, PadProto.CAL_TRIGGERS, 2)); break;
            case CAL_USER: send("the user's stick calibration", PadProto.readFlash(third, PadProto.CAL_USER, PadProto.USER_LEN)); break;
            case IDENTITY: send("serial number", PadProto.readFlash(third, PadProto.IDENTITY, PadProto.IDENTITY_LEN)); break;
            /* these two and the lights: 1 over Bluetooth in every source, whatever the flash reads needed */
            case MASK: send("feature mask", PadProto.featureMask(ble)); break;
            case ENABLE: send("feature enable", PadProto.featureEnable(ble)); break;
            case LIGHTS: send("lights", PadProto.lights(ble, player)); lit = player; break;
            case START: { int[] c = USB_START[start]; send("start " + start, PadProto.command(third, c[0], c[1], java.util.Arrays.copyOfRange(c, 2, c.length))); break; }
            default: break;
        }
    }
    private void send(String what, byte[] c) { sent = c; asking = what + String.format(" (%02x/%02x)", c[0], c[3]); asked = io.command(c); }
    private void say(String what) { listener.note(this, what); }
    /** PadBle: something for the log that only it knows. */
    void note(String what) { listener.note(this, what); }
    private void lose(String why) {
        if (step == Step.CLOSED) return;
        say("given up at " + step + ": " + why);
        step = Step.CLOSED;
        state.rest();
        io.close();
        listener.lost(this, why);
    }
}
