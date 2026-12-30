/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

/**
 * Xelee connects only the wireless GameCube controller. PadLink, PadBle, PadSearch, PadBook and PadRate come from the same
 * author's Android ports of Dusklight and Smash Ultimate, as this does; kept close to them, so that what is learnt there can be
 * copied over. PadHub, PadService and PadClient are Xelee's own.
 * What the Switch 2 era controllers say and understand (wireless GameCube controller, Joy-Con 2, Switch 2 Pro),
 * over Bluetooth LE and over USB. They are no standard HID devices, so neither Android nor SDL on Android knows them.
 *
 * This is our own code, written from facts about the protocol published by: SDL 3.4.18 SDL_hidapi_switch2.c (zlib licence;
 * USB), github.com/ndeadly/switch2_controller_research (notes on the protocol), github.com/JoeGeC/joycon2android
 * docs/protocol.md (GPL-3.0; Bluetooth LE) and github.com/darthcloud/BlueRetro sw2.c (Apache-2.0; Bluetooth LE).
 * No Android types here: tools/pad_test tests it with plain Java. Nothing on the path of a report allocates memory.
 */
final class PadProto {
    private PadProto() {}

    /* kinds of controller */
    static final int NONE = 0, GAMECUBE = 1, PRO2 = 2, JOYCON_L = 3, JOYCON_R = 4;

    /* the advert's manufacturer data (after the company number): 3..4 vendor, 5..6 product, 10..15 the console it calls */
    static final int COMPANY = 0x0553, NINTENDO = 0x057e;

    static final String SERVICE = "ab7de9be-89fe-49ad-828f-118f09df7fd0";
    static final String INPUT = "ab7de9be-89fe-49ad-828f-118f09df7fd2";              /* report 0x05, the same for every kind */
    static final String COMMAND = "649d4ac9-8eb7-4e6c-af44-1ea54fe5f005";
    static final String REPLY = "c765a961-d9d8-4d36-a20a-5315b111836a";
    static final String CCCD = "00002902-0000-1000-8000-00805f9b34fb";
    private static final String[] RUMBLE = {null, "3f8fb670-ab25-45bf-b540-38c72834d064", "cc483f51-9258-427d-a939-630c31f72b05",
            "289326cb-a471-485d-a8f4-240c14f18241", "fa19b0fb-cd1f-46a7-84a1-bbb09e00c149"};
    static String rumbleUuid(int kind) { return kind >= GAMECUBE && kind <= JOYCON_R ? RUMBLE[kind] : null; }

    static int kindOfProduct(int product) {
        switch (product) {
            case 0x2073: return GAMECUBE;
            case 0x2069: return PRO2;
            case 0x2067: return JOYCON_L;
            case 0x2066: return JOYCON_R;
            default: return NONE;
        }
    }
    static String kindName(int kind) {
        switch (kind) {
            case GAMECUBE: return "GameCube Controller";
            case PRO2: return "Switch 2 Pro Controller";
            case JOYCON_L: return "Joy-Con 2 (left)";
            case JOYCON_R: return "Joy-Con 2 (right)";
            default: return "Controller";
        }
    }
    private static int u8(byte[] b, int i) { return b[i] & 0xff; }
    private static int u16(byte[] b, int i) { return u8(b, i) | u8(b, i + 1) << 8; }

    /** The kind of controller that sends this advert, NONE = none of ours. d = the data after the company number. */
    static int advertKind(byte[] d) { return d == null || d.length < 7 || u16(d, 3) != NINTENDO ? NONE : kindOfProduct(u16(d, 5)); }
    /** SYNC is held: it looks for anybody. Otherwise it calls the console it was last used with, and would not answer us. */
    static boolean advertSync(byte[] d) {
        if (d == null || d.length < 16) return false;
        for (int i = 10; i < 16; i++) if (d[i] != 0) return false;
        return true;
    }
    /** The product number in an advert of this company, -1 = too short to have one. */
    static int advertProduct(byte[] d) { return d == null || d.length < 7 ? -1 : u16(d, 5); }
    /**
     * An advert for the log: everything but the address of the console it calls (bytes 10..15), which is the one thing in it
     * that belongs to somebody. A real unit sends 24 bytes: 01 00 03, vendor, product, 00 01, 00 (81 = it wakes its console),
     * the address, 0f 00.. (ndeadly's notes).
     */
    static String advertText(byte[] d) {
        if (d == null) return "no data";
        StringBuilder s = new StringBuilder();
        s.append(d.length).append(" bytes ");
        for (int i = 0; i < d.length; i++) {
            if (i >= 10 && i < 16) { if (i == 10) s.append(advertSync(d) ? " [nobody] " : " [a console] "); continue; }
            s.append(String.format("%02x", d[i]));
        }
        return s.toString();
    }
    static String hex(byte[] b, int at, int n) {
        StringBuilder s = new StringBuilder();
        for (int i = at; b != null && i < at + n && i < b.length; i++) s.append(String.format("%02x", b[i]));
        return s.toString();
    }

    /* ---------------------------------------------------------------- commands: id, 0x91, 0 USB / 1 Bluetooth, sub, 0, length, 0, 0, data
     * The sources do not agree on the third byte of a flash read over Bluetooth (BlueRetro and ndeadly: 1; joycon2android: 0,
     * "1 gets no reply"): PadLink tries 1 when 0 gets no answer. Features and lights go with 1 in every source */
    static byte[] command(boolean ble, int id, int sub, int... data) {
        byte[] c = new byte[8 + data.length];
        c[0] = (byte) id; c[1] = (byte) 0x91; c[2] = (byte) (ble ? 1 : 0); c[3] = (byte) sub; c[5] = (byte) data.length;
        for (int i = 0; i < data.length; i++) c[8 + i] = (byte) data[i];
        return c;
    }
    static byte[] readFlash(boolean ble, int address, int length) {
        return command(ble, 0x02, 0x04, length, 0x7e, 0, 0, address & 255, address >> 8 & 255, address >> 16 & 255, address >> 24 & 255);
    }
    private static final int F_BUTTONS = 1, F_STICKS = 2, F_MOTION = 4, F_RUMBLE = 0x20;
    static byte[] featureMask(boolean ble) { return command(ble, 0x0c, 0x02, F_BUTTONS | F_STICKS | F_MOTION | F_RUMBLE, 0, 0, 0); }
    static byte[] featureEnable(boolean ble) { return command(ble, 0x0c, 0x04, F_BUTTONS | F_STICKS | F_RUMBLE, 0, 0, 0); }      /* no motion: it costs the battery */
    /** player 0..7; -1 = no light */
    static byte[] lights(boolean ble, int player) { return command(ble, 0x09, 0x07, playerLights(player), 0, 0, 0, 0, 0, 0, 0); }
    static int playerLights(int player) {
        final int[] p = {1, 3, 7, 15, 9, 5, 13, 6};
        return player >= 0 && player < 8 ? p[player] : 0;
    }
    static boolean isReply(byte[] r, int n, int id, int sub) { return r != null && n >= 8 && r.length >= n && u8(r, 0) == id && u8(r, 1) == 1 && u8(r, 3) == sub; }
    /** Where the data of a flash reply starts, or -1: not the reply for this address and length. */
    static int flashData(byte[] r, int n, int address, int length) {
        if (!isReply(r, n, 0x02, 0x04) || n < 16 + length || u8(r, 8) < length) return -1;
        return (u16(r, 12) | u16(r, 14) << 16) == address ? 16 : -1;
    }

    /* ---------------------------------------------------------------- calibration kept in the controller */
    static final int CAL_FIRST = 0x130a8, CAL_SECOND = 0x130e8, CAL_TRIGGERS = 0x13140, CAL_USER = 0x1fc040;      /* user: B2 A1 + 9 bytes, the second stick 0x20 later */
    /* the first block of the flash: two bytes, then the serial number (SDL_hidapi_switch2.c, UpdateDeviceIdentity). It is the same over
     * Bluetooth and by cable: the one thing that says that two connections are one controller */
    static final int IDENTITY = 0x13000, IDENTITY_LEN = 18;
    static final String SERIAL_TEXT = "[A-Za-z0-9._-]{6,16}";
    /** null: none, or nothing that tells one controller from another */
    static String serial(byte[] b, int at) {
        StringBuilder s = new StringBuilder();
        boolean differ = false;
        for (int i = at + 2; i < at + IDENTITY_LEN && i < b.length && b[i] != 0; i++) { s.append((char) u8(b, i)); differ |= b[i] != b[at + 2]; }
        String t = s.toString().trim();
        return differ && t.matches(SERIAL_TEXT) ? t : null;
    }
    static final int CAL_LEN = 9, USER_LEN = 0x2b, USER_SECOND = 0x20;

    /** One stick: the raw centre, and the travel to the right / left / up / down. */
    static final class Stick {
        int cx = 2048, cy = 2048, right = 1250, left = 1250, up = 1250, down = 1250;      /* until the controller's own values are read */
        boolean read;
        private int seen, sx, sy;
        Stick() { }
        Stick(int travel) { right = left = up = down = travel; }

        /** 9 bytes: centre, travel right and up, travel left and down, two 12-bit numbers each. Kept only if plausible. */
        boolean parse(byte[] b, int at) {
            if (b == null || at < 0 || b.length < at + CAL_LEN) return false;
            int x = lo(b, at), y = hi(b, at), r = lo(b, at + 3), u = hi(b, at + 3), l = lo(b, at + 6), d = hi(b, at + 6);
            if (x < 1200 || x > 2900 || y < 1200 || y > 2900) return false;
            if (r < 500 || l < 500 || u < 500 || d < 500 || r > 2200 || l > 2200 || u > 2200 || d > 2200) return false;
            cx = x; cy = y; right = r; up = u; left = l; down = d; read = true;
            return true;
        }
        /** Without the controller's own values: the centre is the mean of the first reports, if the stick rests near the middle. */
        void learn(int x, int y) {
            if (read || seen >= 8 || Math.abs(x - 2048) > 350 || Math.abs(y - 2048) > 350) return;
            sx += x; sy += y;
            if (++seen == 8) { cx = sx / 8; cy = sy / 8; }
        }
        int x(int raw) { return scale(raw - cx, raw >= cx ? right : left); }
        int y(int raw) { return -scale(raw - cy, raw >= cy ? up : down); }                /* SDL: down is positive */
        private static int scale(int v, int span) { return Math.max(-32767, Math.min(32767, v * 32767 / span)); }
    }
    static int lo(byte[] b, int i) { return u8(b, i) | (b[i + 1] & 0x0f) << 8; }
    static int hi(byte[] b, int i) { return u8(b, i + 1) >> 4 | u8(b, i + 2) << 4; }

    /* ---------------------------------------------------------------- input */
    /* the 32 button bits of report 0x05 (its bytes 4..7) */
    static final int Y = 1, X = 2, B = 4, A = 8, SR_R = 0x10, SL_R = 0x20, R = 0x40, ZR = 0x80;
    static final int MINUS = 0x100, PLUS = 0x200, STICK_R = 0x400, STICK_L = 0x800, HOME = 0x1000, CAPTURE = 0x2000, CHAT = 0x4000;
    static final int DOWN = 0x10000, UP = 0x20000, RIGHT = 0x40000, LEFT = 0x80000, SR_L = 0x100000, SL_L = 0x200000, L = 0x400000, ZL = 0x800000;
    static final int GR = 0x1000000, GL = 0x2000000;
    private static final int DPAD = DOWN | UP | RIGHT | LEFT;
    /* pairs {bit, SDL_GamepadButton}. GameCube: where aurora's layout for this controller looks for each (g_defaultButtonsGamecube:
     * A south, B west, X east, Y north, Z right shoulder, the triggers' clicks MISC3 and MISC4). ZL is the left shoulder, Home the
     * guide button, Capture MISC1, Chat MISC2: the game has no use for them */
    private static final int[][] MAP = {{},
            {A, 0, B, 2, X, 1, Y, 3, HOME, 5, PLUS, 6, ZL, 9, ZR, 10, UP, 11, DOWN, 12, LEFT, 13, RIGHT, 14, CAPTURE, 15, CHAT, 21, L, 22, R, 23},
            {B, 0, A, 1, Y, 2, X, 3, MINUS, 4, HOME, 5, PLUS, 6, STICK_L, 7, STICK_R, 8, L, 9, R, 10, UP, 11, DOWN, 12, LEFT, 13, RIGHT, 14, CAPTURE, 15, GR, 16, GL, 17, CHAT, 23},
            {MINUS, 4, STICK_L, 7, L, 9, UP, 11, DOWN, 12, LEFT, 13, RIGHT, 14, ZL, 15, CAPTURE, 18, SL_L, 19, SR_L, 20},
            {B, 0, A, 1, X, 2, Y, 3, HOME, 5, PLUS, 6, STICK_R, 8, R, 10, ZR, 16, SL_R, 19, SR_R, 20}};
    static int mapButtons(int kind, int raw) {
        int[] m = MAP[kind];
        int out = 0;
        for (int i = 0; i < m.length; i += 2) if ((raw & m[i]) != 0) out |= 1 << m[i + 1];
        return out;
    }

    /** The state of one controller as the virtual gamepad gets it. Written by the thread that reads it. */
    static final class State {
        static final int REST = -32768;                             /* a virtual trigger at rest: SDL reads 0 as half pressed */
        volatile int raw, buttons, lx, ly, rx, ry, lt = REST, rt = REST, millivolt, power;      /* the battery: PadCharge; power: 0x20 = full, about 0x34 = being charged (ndeadly) */
        void rest() { raw = buttons = lx = ly = rx = ry = 0; lt = rt = REST; }
        boolean resting() { return raw == 0 && lx == 0 && ly == 0 && rx == 0 && ry == 0 && lt == REST && rt == REST; }
    }

    private static final int MIN_REPORT = 0x10, FULL_REPORT = 0x3e;
    /** Reads report 0x05: 63 bytes over Bluetooth, over USB the same after the report's number. */
    static final class Decoder {
        int kind;
        final Stick first, second;                                  /* a Joy-Con has only the first, wherever its bytes are */
        int zeroL = ZERO, zeroR = ZERO;                             /* the triggers' rest, until it is read or learnt */
        private boolean read;
        private int seen, sumL, sumR;
        private static final int ZERO = 45, LEARN = 8, HIGHEST = 70;
        int bad, late;                                              /* thrown away: garbled, out of order */
        private int last, lateRun;
        private boolean any;
        /* the GameCube controller's travel until its own is read: BlueRetro, adapter/wireless/sw2.c, sw2_gc_axes_meta */
        Decoder(int kind) { this.kind = kind; first = kind == GAMECUBE ? new Stick(1225) : new Stick(); second = kind == GAMECUBE ? new Stick(1120) : new Stick(); }

        /** false: the report is thrown away and s keeps what it had */
        boolean decode(byte[] b, int at, int n, State s) {
            if (b == null || n < MIN_REPORT || at < 0 || at + n > b.length || kind == NONE) { bad++; return false; }
            int raw = u16(b, at + 4) | u16(b, at + 6) << 16;
            if ((raw & DPAD) == DPAD) { bad++; return false; }      /* four directions at once: no controller can do that */
            int no = u16(b, at) | u16(b, at + 2) << 16, step = no - last;
            if (any && step < 0 && step > -64 && lateRun < 8) { late++; lateRun++; return false; }      /* older than the one before; 8 in a row: it counts anew */
            lateRun = 0; any = true; last = no;
            int p = at + (kind == JOYCON_R ? 13 : 10), x = lo(b, p), y = hi(b, p);
            if (usable(x, y)) { first.learn(x, y); s.lx = first.x(x); s.ly = first.y(y); }
            if (kind == GAMECUBE || kind == PRO2) {
                x = lo(b, at + 13); y = hi(b, at + 13);
                if (usable(x, y)) { second.learn(x, y); s.rx = second.x(x); s.ry = second.y(y); }
            }
            if (kind == GAMECUBE) {
                if (n >= FULL_REPORT) { learn(u8(b, at + 0x3c), u8(b, at + 0x3d)); s.lt = trigger(u8(b, at + 0x3c), zeroL); s.rt = trigger(u8(b, at + 0x3d), zeroR); }
                /* the click at the end of the travel: the analog value stops below its top on real units (joycon2android measured
                 * 170 to 196 on three), so the click is what says "all the way". Also when the report is too short for the analog part */
                if ((raw & L) != 0) s.lt = PULLED; else if (n < FULL_REPORT) s.lt = State.REST;
                if ((raw & R) != 0) s.rt = PULLED; else if (n < FULL_REPORT) s.rt = State.REST;
            }
            else if (kind == PRO2) { s.lt = (raw & ZL) != 0 ? 32767 : State.REST; s.rt = (raw & ZR) != 0 ? 32767 : State.REST; }
            if (n >= 0x22) { s.millivolt = u16(b, at + 0x1f); s.power = u8(b, at + 0x21); }
            s.raw = raw;
            s.buttons = mapButtons(kind, raw);
            return true;
        }
        /* a stick that is not measured yet reads 0,0 or all ones: that is no full push into a corner */
        private static boolean usable(int x, int y) { return !(x == 0 && y == 0) && !(x == 4095 && y == 4095); }
        /* Without the controller's own values the triggers' rest is the mean of the first reports in which both are near it: with
         * a fixed number a rest a little above it was a constant pull of 1 or 2 %. Until then the number is on the safe side */
        private void learn(int l, int r) {
            if (read || seen >= LEARN || l == 0 || r == 0 || l > HIGHEST || r > HIGHEST) return;
            sumL += l; sumR += r;
            if (++seen == LEARN) { zeroL = (sumL + LEARN / 2) / LEARN; zeroR = (sumR + LEARN / 2) / LEARN; }
        }
        void triggers(byte[] b, int at) {
            if (b == null || at < 0 || b.length < at + 2) return;
            int l = u8(b, at), r = u8(b, at + 1);
            if (l <= 0 || l >= 100 || r <= 0 || r >= 100) return;     /* an empty flash reads 255 */
            zeroL = l; zeroR = r; read = true;
        }
        void user(byte[] b, int at) {
            if (b == null || at < 0 || b.length < at + USER_LEN) return;
            if (u8(b, at) == 0xb2 && u8(b, at + 1) == 0xa1) first.parse(b, at + 2);
            if (u8(b, at + USER_SECOND) == 0xb2 && u8(b, at + USER_SECOND + 1) == 0xa1) second.parse(b, at + USER_SECOND + 2);
        }
    }
    /* Where a trigger's analog travel ends: BlueRetro has 195 counts above the rest, SDL 232 absolute, joycon2android measured
     * 170 to 196 absolute on three real units (rest near 40). The lowest, so that a full pull is always full; the click (decode)
     * says so too. The first counts are slack */
    private static final int TRIGGER_TRAVEL = 130, TRIGGER_TOP = 232, TRIGGER_SLACK = 6;
    /* A trigger that is all the way in, as SDL's axis: 180 of the console's 255, which is what aurora gives the game for the click
     * (pad.cpp). A console's trigger ends there too, not at 255: with 255 a light shield was full after half of the travel (the
     * game takes 140 as full) */
    static final int PULLED = State.REST + 180 * 65535 / 255;
    static int trigger(int v, int zero) {
        int from = zero + TRIGGER_SLACK, to = Math.min(zero + TRIGGER_TRAVEL, TRIGGER_TOP);
        if (v <= from) return State.REST;
        if (v >= to) return PULLED;
        return State.REST + (v - from) * (PULLED - State.REST) / (to - from);
    }

    /* ---------------------------------------------------------------- rumble */
    /** Turns two strengths (0..65535) into the controller's packets; out needs 64 bytes, the result is the length. */
    static final class Rumble {
        private int number, charge = -1;                            /* -1: it stands still, its first packet switches it on */
        /** the packet that switched it on was not taken */
        void again() { charge = -1; }
        int packet(int kind, boolean ble, int low, int high, byte[] out) {
            java.util.Arrays.fill(out, (byte) 0);
            if (!ble) out[0] = (byte) (kind == GAMECUBE ? 3 : kind == PRO2 ? 2 : 1);
            out[1] = (byte) (0x50 | number++ & 15);
            if (kind == GAMECUBE) {                                 /* a motor that is on or off: a weaker strength is on for a part of the packets */
                int v = Math.max(low, high);
                if (v <= 0) { out[2] = 2; charge = -1; }             /* brake */
                else { if (charge < 0) charge = 65535 - Math.min(v, 65535); charge += v; if (charge >= 65535) { charge -= 65535; out[2] = 1; } }
                return ble ? 5 : 64;
            }
            /* a coil that plays two tones, 40 bits: high pitch, its strength, low pitch, its strength (10 bits each), three times
             * a packet. Never the whole strength: SDL stops at 44 %, so that it cannot harm the controller */
            long v = 0x187L | (long) ten(high) << 10 | 0x112L << 20 | (long) ten(low) << 30;
            for (int k = 0; k < 3; k++) for (int i = 0; i < 5; i++) out[2 + k * 5 + i] = (byte) (v >> 8 * i);
            if (kind == PRO2) System.arraycopy(out, 1, out, 17, 16);
            return !ble ? 64 : kind == PRO2 ? 33 : 17;
        }
        private static int ten(int v) { return (int) ((long) Math.max(0, Math.min(v, 65535)) * 29000 / 65535) >> 6; }
    }
}
