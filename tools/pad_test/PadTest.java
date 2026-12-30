/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Tests of the controller classes without Android types. Every advert, report and answer here is SYNTHETIC: put together from
 *  the published notes on the protocol (PadProto), not recorded from a controller. */
public final class PadTest {
    private static int pass, fail;
    private static void check(boolean ok, String what) { if (ok) pass++; else { fail++; System.out.println("FAIL  " + what); } }
    private static byte[] hex(String s) { s = s.replace(" ", ""); byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16); return b; }
    private static void put12(byte[] b, int at, int x, int y) { b[at] = (byte) x; b[at + 1] = (byte) (x >> 8 & 15 | (y & 15) << 4); b[at + 2] = (byte) (y >> 4); }

    static byte[] advert(int product, boolean sync) {
        byte[] d = new byte[24];
        d[0] = 1; d[2] = 3; d[3] = 0x7e; d[4] = 5; d[5] = (byte) product; d[6] = (byte) (product >> 8);
        if (!sync) for (int i = 10; i < 16; i++) d[i] = (byte) (0x11 * i);
        return d;
    }
    static byte[] report(int no, int buttons, int lx, int ly, int rx, int ry, int lt, int rt) {
        byte[] b = new byte[63];
        for (int i = 0; i < 4; i++) { b[i] = (byte) (no >> 8 * i); b[4 + i] = (byte) (buttons >> 8 * i); }
        put12(b, 10, lx, ly); put12(b, 13, rx, ry);
        b[0x1f] = (byte) 0xa0; b[0x20] = 0x0f; b[0x3c] = (byte) lt; b[0x3d] = (byte) rt;
        return b;
    }
    static byte[] calibration(int cx, int cy, int right, int up, int left, int down) { byte[] c = new byte[9]; put12(c, 0, cx, cy); put12(c, 3, right, up); put12(c, 6, left, down); return c; }

    private static void adverts() {
        int[] product = {0x2073, 0x2069, 0x2067, 0x2066}, kind = {PadProto.GAMECUBE, PadProto.PRO2, PadProto.JOYCON_L, PadProto.JOYCON_R};
        for (int i = 0; i < 4; i++) { check(PadProto.advertKind(advert(product[i], true)) == kind[i], "advert " + Integer.toHexString(product[i])); check(PadProto.rumbleUuid(kind[i]) != null, "its rumble channel"); }
        check(PadProto.advertSync(advert(0x2073, true)) && !PadProto.advertSync(advert(0x2073, false)), "SYNC held, or calling its console");
        check(PadProto.advertKind(null) == 0 && PadProto.advertKind(new byte[6]) == 0 && !PadProto.advertSync(new byte[15]) && !PadProto.advertSync(null), "short adverts");
        check(PadProto.advertKind(advert(0x2009, true)) == 0 && PadProto.advertKind(new byte[24]) == 0, "somebody else's advert");
        /* the log: everything but the console's address */
        String t = PadProto.advertText(advert(0x2073, false)), y = PadProto.advertText(advert(0x2073, true));
        check(t.contains("0100037e057320") && t.contains("[a console]") && !t.contains("aabbcc") && !t.contains("bbccdd") && !t.contains("ddeeff"), "an advert in the log, without the address it calls: " + t);
        check(y.contains("[nobody]") && y.startsWith("24 bytes") && PadProto.advertText(null).equals("no data") && PadProto.advertText(new byte[3]).contains("000000"), "with SYNC: " + y);
        check(PadProto.advertProduct(advert(0x2073, true)) == 0x2073 && PadProto.advertProduct(advert(0x1234, true)) == 0x1234 && PadProto.advertProduct(new byte[4]) == -1, "the product, also of one we do not know");
    }
    private static void commands() {
        check(Arrays.equals(PadProto.readFlash(true, 0x130a8, 9), hex("02910104 00080000 097e0000 a8300100")), "flash read");
        check(Arrays.equals(PadProto.featureMask(true), hex("0c910102 00040000 27000000")) && Arrays.equals(PadProto.featureEnable(false), hex("0c910004 00040000 23000000")), "features");
        check(Arrays.equals(PadProto.lights(true, 0), hex("09910107 00080000 01000000 00000000")), "light 1");
        check(PadProto.playerLights(-1) == 0 && PadProto.playerLights(8) == 0 && PadProto.playerLights(3) == 15, "lights");
    }
    private static void sticks() {
        PadProto.Stick s = new PadProto.Stick();
        check(s.parse(calibration(2100, 1990, 1300, 1310, 1200, 1210), 0) && s.cx == 2100 && s.cy == 1990 && s.right == 1300 && s.up == 1310 && s.left == 1200 && s.down == 1210, "calibration's six numbers");
        check(s.x(2100) == 0 && s.x(3400) == 32767 && s.x(900) == -32767 && s.x(4095) == 32767 && s.x(0) == -32767, "x");
        check(s.y(1990) == 0 && s.y(1990 + 1310) == -32767 && s.y(1990 - 1210) == 32767 && s.y(1990 + 655) == -16383, "y: up is negative");
        byte[] none = new byte[9]; Arrays.fill(none, (byte) 0xff);
        check(!s.parse(none, 0) && !s.parse(new byte[9], 0) && !s.parse(new byte[8], 0) && !s.parse(null, 0) && s.cx == 2100, "an empty or short one changes nothing");
        PadProto.Stick l = new PadProto.Stick();
        for (int i = 0; i < 20; i++) l.learn(i == 3 ? 3900 : 2148, 1948);
        check(l.cx == 2148 && l.cy == 1948, "without calibration the centre is learnt, a push does not count");
        PadProto.Decoder g = new PadProto.Decoder(PadProto.GAMECUBE), p = new PadProto.Decoder(PadProto.PRO2);
        check(g.first.right == 1225 && g.first.down == 1225 && g.second.left == 1120 && g.second.up == 1120 && p.first.right == 1250, "the travel until the controller's own is read");
    }
    private static void triggers() {
        check(PadProto.trigger(30, 30) == -32768 && PadProto.trigger(0, 30) == -32768 && PadProto.trigger(35, 30) == -32768, "at rest: the bottom, with some slack");
        check(PadProto.trigger(225, 30) == PadProto.PULLED && PadProto.trigger(255, 30) == PadProto.PULLED && PadProto.trigger(232, 60) == PadProto.PULLED, "full pull is full");
        int last = -40000; boolean up = true;
        for (int v = 0; v < 256; v++) { int t = PadProto.trigger(v, 33); up &= t >= last; last = t; }
        check(up, "never falls"); check(Math.abs(PadProto.trigger(98, 30) - (PadProto.PULLED - 32768) / 2) < 700, "half way"); check((PadProto.PULLED + 32768) * 255 / 65535 == 180, "all the way in is the 180 that a click is");
        /* real units: the analog travel ends at 170 to 196 (rest near 40), then comes the click */
        check(PadProto.trigger(170, 40) == PadProto.PULLED && PadProto.trigger(196, 45) == PadProto.PULLED, "the end of the analog travel of a real unit is a full pull");
        PadProto.Decoder d = new PadProto.Decoder(PadProto.GAMECUBE); PadProto.State s = new PadProto.State(); d.triggers(new byte[] {40, 40}, 0);
        d.decode(report(1, PadProto.L, 2048, 2048, 2048, 2048, 120, 40), 0, 63, s); check(s.lt == PadProto.PULLED && s.rt == -32768, "the click at the end is a full pull, whatever the analog value says");
        d.decode(report(2, PadProto.R, 2048, 2048, 2048, 2048, 0, 0), 0, 0x20, s); check(s.rt == PadProto.PULLED && s.lt == -32768, "a short report (small MTU): the click still pulls");
        d.decode(report(3, 0, 2048, 2048, 2048, 2048, 100, 40), 0, 63, s); check(s.lt > -32768 && s.lt < PadProto.PULLED && s.rt == -32768, "half pulled without the click");
    }
    private static void reports() {
        PadProto.Decoder d = new PadProto.Decoder(PadProto.GAMECUBE);
        PadProto.State s = new PadProto.State();
        check(s.lt == -32768 && s.rt == -32768 && s.resting(), "before the first report the triggers rest at -32768");
        d.first.parse(calibration(2048, 2048, 1200, 1200, 1200, 1200), 0); d.second.parse(calibration(2048, 2048, 1000, 1000, 1000, 1000), 0);
        check(d.decode(report(1, PadProto.A | PadProto.ZR | PadProto.ZL | PadProto.PLUS | PadProto.UP, 3248, 2048, 2048, 1048, 30, 255), 0, 63, s), "a whole one");
        check(s.buttons == (1 | 1 << 10 | 1 << 9 | 1 << 6 | 1 << 11), "GameCube: A south, Z right shoulder, ZL left shoulder, start, up"); check(s.lx == 32767 && s.ly == 0 && s.rx == 0 && s.ry == 32767, "both sticks"); check(s.lt == -32768 && s.rt == PadProto.PULLED, "triggers"); check(s.millivolt == 4000, "battery");
        int before = s.buttons;
        check(!d.decode(report(2, 0, 0, 0, 0, 0, 0, 0), 0, 9, s) && !d.decode(null, 0, 63, s) && !d.decode(new byte[20], 0, 63, s) && !d.decode(new byte[63], 10, 63, s) && s.buttons == before && d.bad == 4, "short ones are thrown away, the state stays");
        byte[] ff = new byte[63]; Arrays.fill(ff, (byte) 0xff);
        check(!d.decode(ff, 0, 63, s) && s.buttons == before, "all ones: garbled");
        check(d.decode(report(5, 0, 2048, 2048, 2048, 2048, 30, 30), 0, 63, s) && s.resting(), "everything released");
        check(!d.decode(report(4, PadProto.A, 2048, 2048, 2048, 2048, 30, 30), 0, 63, s) && s.buttons == 0 && d.late == 1, "an older one does not press again");
        check(d.decode(report(6, 0, 0, 0, 4095, 4095, 30, 30), 0, 63, s) && s.lx == 0 && s.rx == 0, "sticks not measured yet are no push into a corner");
        int took = 0; for (int i = 0; i < 12; i++) if (d.decode(report(i - 20, 0, 2048, 2048, 2048, 2048, 30, 30), 0, 63, s)) took++;
        check(took > 0, "a counter that starts again is followed");
        check(d.decode(report(-1, 0, 2048, 2048, 2048, 2048, 30, 30), 0, 63, s) && d.decode(report(0, 0, 2048, 2048, 2048, 2048, 30, 30), 0, 63, s) && d.decode(report(1, 0, 2048, 2048, 2048, 2048, 30, 30), 0, 63, s), "it overflows");
        check(d.decode(Arrays.copyOf(report(2, PadProto.B, 2048, 2048, 2048, 2048, 255, 255), 20), 0, 20, s) && s.buttons == 1 << 2 && s.lt == -32768, "20 bytes (a small MTU): buttons and sticks, no analog triggers");

        PadProto.Decoder p = new PadProto.Decoder(PadProto.PRO2); PadProto.State q = new PadProto.State();
        p.decode(report(1, PadProto.B | PadProto.ZL | PadProto.MINUS | PadProto.GR, 2048, 2048, 2048, 2048, 0, 0), 0, 63, q);
        check(q.buttons == (1 | 1 << 4 | 1 << 16) && q.lt == 32767 && q.rt == -32768, "Pro: B south, ZL a full trigger, ZR at rest");
        PadProto.Decoder l = new PadProto.Decoder(PadProto.JOYCON_L), r = new PadProto.Decoder(PadProto.JOYCON_R);
        l.decode(report(1, PadProto.LEFT | PadProto.SL_L | PadProto.ZL | PadProto.A, 3298, 2048, 0, 0, 0, 0), 0, 63, q); check(q.buttons == (1 << 13 | 1 << 19 | 1 << 15) && q.lx == 32767, "left Joy-Con: its own buttons only");
        r.decode(report(1, PadProto.A | PadProto.SR_R | PadProto.HOME, 0, 0, 2048, 3298, 0, 0), 0, 63, q); check(q.buttons == (1 << 1 | 1 << 20 | 1 << 5) && q.ly == -32767 && q.lx == 0, "right Joy-Con: its stick is in the second place");
        byte[] usb = new byte[64]; usb[0] = 5; System.arraycopy(report(7, PadProto.X, 2048, 2048, 2048, 2048, 0, 0), 0, usb, 1, 63);
        check(p.decode(usb, 1, 63, q) && q.buttons == 8, "over USB: after the report's number");
        Random rnd = new Random(1); boolean fine = true;
        for (int i = 0; i < 200000; i++) { byte[] b = new byte[rnd.nextInt(80)]; rnd.nextBytes(b); d.decode(b, 0, b.length, s); fine &= s.lx >= -32767 && s.lx <= 32767 && s.ry >= -32767 && s.ry <= 32767 && s.lt >= -32768 && s.rt <= PadProto.PULLED; }
        check(fine, "200000 random ones: no exception, nothing out of range");
    }
    private static void rumble() {
        PadProto.Rumble r = new PadProto.Rumble(); byte[] o = new byte[64];
        check(r.packet(PadProto.GAMECUBE, true, 65535, 0, o) == 5 && Arrays.equals(Arrays.copyOf(o, 5), hex("00 50 01 00 00")), "GameCube on, with the first packet"); r.packet(PadProto.GAMECUBE, true, 0, 0, o); check(o[1] == 0x51 && o[2] == 2, "and braked");
        int on = 0; for (int i = 0; i < 100; i++) { r.packet(PadProto.GAMECUBE, true, 0, 32768, o); on += o[2]; } check(on >= 49 && on <= 51, "half strength: on for half of the packets"); r.packet(PadProto.GAMECUBE, true, 0, 0, o); r.packet(PadProto.GAMECUBE, true, 2000, 0, o); check(o[2] == 1, "however weak: its first packet is felt, or a short one never would be");
        check(r.packet(PadProto.JOYCON_L, true, 65535, 65535, o) == 17 && r.packet(PadProto.PRO2, true, 65535, 65535, o) == 33 && o[1] == o[17] && o[2] == o[18], "lengths");
        long v = 0; for (int i = 4; i >= 0; i--) v = v << 8 | o[2 + i] & 255; check((v & 1023) == 0x187 && (v >> 20 & 1023) == 0x112 && (v >> 10 & 1023) == 453 && v >> 30 == 453, "two tones, never above 44 %");
        check(r.packet(PadProto.PRO2, false, 1, 1, o) == 64 && o[0] == 2, "over USB");
    }

    /* ---------------------------------------------------------------- a played controller */
    private static final class Fake implements PadLink.Io, PadLink.Listener {
        final PadLink l; final List<String> did = new ArrayList<>(); long now = 1000;
        boolean refuse, dumb, noInput, onlyOne, garbled, deafMtu; final List<String> notes = new ArrayList<>(); final List<Integer> other = new ArrayList<>();      /* other: the third byte of every command that is no flash read */ int side, closed, readyN, lostN, rumbles, stops, no; String why;
        byte[] waiting; long askedAt; String sub; boolean mtu, disc;
        int lose; final List<Boolean> listening = new ArrayList<>();      /* lose: so many flash reads it would answer are lost on the way */
        final byte[] flash = new byte[0x200000];
        Fake(int kind, boolean ble) {
            side = kind; Arrays.fill(flash, (byte) 0xff);
            System.arraycopy(calibration(2000, 2100, 1200, 1200, 1200, 1200), 0, flash, PadProto.CAL_FIRST, 9);
            System.arraycopy(calibration(2010, 2110, 1100, 1100, 1100, 1100), 0, flash, PadProto.CAL_SECOND, 9);
            flash[PadProto.CAL_TRIGGERS] = 40; flash[PadProto.CAL_TRIGGERS + 1] = 41;
            l = new PadLink(kind, ble, this, this, now);
        }
        public boolean mtu(int n) { if (refuse) return false; did.add("mtu " + n); return mtu = true; }
        public boolean discover() { if (refuse) return false; did.add("discover"); return disc = true; }
        public boolean subscribe(String c) { if (refuse) return false; check(waiting == null && sub == null, "one operation at a time"); did.add(c.equals(PadProto.INPUT) ? "input" : "answers"); sub = c; return true; }
        public boolean command(byte[] c) { if (refuse) return false; check(l.isReady() || waiting == null || now - askedAt >= 500, "one command at a time, a new try after half a second"); askedAt = now; check(c[0] != 0x15, "never the pairing command"); did.add(String.format("%02x/%02x", c[0], c[3])); waiting = c; if (c[0] == 2) third.add((int) c[2]); else other.add((int) c[2]); return true; }
        public void note(PadLink x, String what) { notes.add(what); }
        boolean noted(String part) { for (String n : notes) if (n.contains(part)) return true; return false; }
        public boolean rumble(byte[] d, int n) { if (refuse) return false; if (d[2] == 2) stops++; else rumbles++; return true; }
        public void fast() { did.add("fast"); }
        public void listen(boolean on) { listening.add(on); }
        final List<String> none = new ArrayList<>();                /* channels it does not have */
        public boolean can(String c) { return !none.contains(c); }
        Fake serial(String t) { Arrays.fill(flash, PadProto.IDENTITY, PadProto.IDENTITY + 18, (byte) 0); for (int i = 0; i < t.length(); i++) flash[PadProto.IDENTITY + 2 + i] = (byte) t.charAt(i); return this; }
        public void close() { closed++; }
        public void ready(PadLink x) { readyN++; }
        public void lost(PadLink x, String w) { lostN++; why = w; check(x.state.resting(), "everything is released when the listener hears of it"); }
        byte[] answer(byte[] c) {
            byte[] r = new byte[16 + 0x4f]; r[0] = c[0]; r[1] = 1; r[2] = c[2]; r[3] = c[3]; r[5] = (byte) 0xf8;
            if (c[0] != 2) return Arrays.copyOf(r, 8);
            int at = c[12] & 255 | (c[13] & 255) << 8 | (c[14] & 255) << 16, n = c[8];
            r[8] = (byte) n; System.arraycopy(c, 12, r, 12, 4); System.arraycopy(flash, at, r, 16, n);
            return Arrays.copyOf(r, 16 + n);
        }
        final List<Integer> third = new ArrayList<>();              /* the third byte of each calibration read */
        void run(int ms) {
            for (long end = now + ms; now < end; ) {
                now += 15;
                if (mtu && !deafMtu) { mtu = false; l.gotMtu(247, true, now); }
                else if (disc) { disc = false; l.gotServices(side, now); }
                else if (sub != null) { String c = sub; sub = null; l.subscribed(c, true, now); }
                else if (waiting != null && !dumb && !(onlyOne && waiting[0] == 2 && waiting[2] != 1) && waiting[0] == 2 && lose > 0) { lose--; waiting = null; }
                else if (waiting != null && !dumb && !(onlyOne && waiting[0] == 2 && waiting[2] != 1)) { byte[] c = waiting; waiting = null; byte[] r = answer(c); l.reply(r, r.length, now); }
                else if (waiting != null && now % 600 < 15) waiting = null;
                if (!noInput && !l.isClosed() && (did.contains("input") || did.contains("03/0d"))) send(0);
                l.tick(now);
            }
        }
        boolean send(int buttons) { return l.report(report(++no, buttons, 2000, 2100, 2010, 2110, 40, 41), 0, 63, now); }
    }
    private static void link() {
        Fake f = new Fake(PadProto.GAMECUBE, true); f.l.want(0, 0, 0); f.l.connected(f.now); f.run(1000);
        check(f.l.isReady() && f.readyN == 1, "GameCube over Bluetooth starts"); check(f.did.subList(0, 4).equals(Arrays.asList("mtu 247", "discover", "answers", "input")), "MTU before the services, then the answers and the input before any command: " + f.did);
        check(f.did.indexOf("input") < f.did.indexOf("02/04") && f.did.contains("09/07"), "the player's light"); check(f.did.indexOf("fast") > f.did.indexOf("09/07") && Collections.frequency(f.did, "fast") == 1, "the short interval is asked for when it is ready, not while it starts: " + f.did);
        check(f.noted("MTU 247") && f.noted("input switched on") && f.noted("left stick calibration (02/04) answered") && f.noted("lights (09/07) answered") && f.noted("first report") && f.noted("63 bytes") && f.noted("ready after"), "every step is in the log: " + f.notes); check(f.l.decoder.first.cx == 2000 && f.l.decoder.second.cx == 2010 && f.l.decoder.zeroL == 40 && f.l.decoder.zeroR == 41, "its calibration is read");
        check(f.send(PadProto.A) && f.l.state.buttons == 1 && f.l.state.lx == 0 && f.l.state.lt == -32768, "a press");
        f.l.want(0, 65535, 0); f.run(300); int n = f.rumbles; check(n >= 9 && n <= 21, "rumble is sent again and again: " + n); f.l.want(0, 0, 0); f.refuse = true; f.run(100); f.refuse = false; f.run(100); check(f.stops == 1 && f.rumbles == n, "the stop is sent until it is taken, once");
        f.l.want(2, 0, 0); f.run(60); check(f.did.get(f.did.size() - 1).equals("09/07"), "another player: another light");
        f.send(PadProto.B); f.noInput = true; boolean released = false; for (int i = 0; i < 40; i++) { f.now += 15; released |= f.l.tick(f.now); } check(released && f.l.state.resting() && f.l.isReady(), "it goes silent with B held: let go within half a second, still connected"); f.noInput = false; check(f.send(PadProto.B) && f.l.state.buttons == 1 << 2, "it speaks again");
        f.l.dropped("test"); check(f.lostN == 1 && f.closed == 1 && f.l.state.resting(), "lost in the middle of a press"); f.l.dropped("again"); f.l.close(); check(f.lostN == 1 && f.closed == 1, "said once"); check(!f.send(PadProto.A) && f.l.state.resting(), "a report after the end does nothing"); f.l.tick(f.now + 99999); check(f.lostN == 1 && !f.l.isReady(), "nor does time");

        for (int k : new int[] {PadProto.PRO2, PadProto.JOYCON_L, PadProto.JOYCON_R}) { Fake g = new Fake(k, true); g.l.connected(g.now); g.run(1000); check(g.l.isReady(), PadProto.kindName(k) + " starts"); }
        Fake w = new Fake(PadProto.JOYCON_L, true); w.side = PadProto.JOYCON_R; w.l.connected(w.now); w.run(1000); check(w.l.kind() == PadProto.JOYCON_R, "the rumble channel it has decides which side it is");
        Fake x = new Fake(PadProto.PRO2, true); x.side = 0; x.l.connected(x.now); x.run(200); check(x.l.isClosed() && x.lostN == 1 && x.closed == 1, "something else: closed");
        Fake m = new Fake(PadProto.GAMECUBE, true); m.dumb = true; m.l.connected(m.now); m.run(12000); check(m.l.isReady() && m.l.decoder.zeroL == 40 && m.l.decoder.zeroR == 41, "it answers nothing: works all the same, with what is usual (" + m.did.size() + " tries)");
        Fake c = new Fake(PadProto.GAMECUBE, true); c.run(6000); check(c.l.isClosed() && c.lostN == 1 && c.why.equals("no connection"), "never connected");
        Fake i = new Fake(PadProto.GAMECUBE, true); i.noInput = true; i.l.connected(i.now); i.run(19000); check(i.l.isClosed() && i.lostN == 1, "no input at all: given up: " + i.why);
        Fake r = new Fake(PadProto.GAMECUBE, true); r.refuse = true; r.l.connected(r.now); r.run(3000); r.refuse = false; r.run(1500); check(r.l.isReady(), "Android is busy for 3 s: it asks again"); Fake z = new Fake(PadProto.GAMECUBE, true); z.refuse = true; z.l.connected(z.now); z.run(21000); check(z.l.isClosed() && z.lostN == 1, "busy for ever: given up");
        for (int step = 0; step < 500; step += 15) { Fake d = new Fake(PadProto.PRO2, true); d.l.connected(d.now); d.run(step); d.l.dropped("test"); check(d.lostN == 1 && d.closed == 1 && d.l.isClosed(), "lost " + step + " ms after the start"); d.run(100); check(d.lostN == 1 && !d.l.isReady(), "and it stays so"); }
        Fake u = new Fake(PadProto.PRO2, false); u.l.connected(u.now); u.run(1500); check(u.l.isReady() && !u.did.contains("mtu 247") && !u.did.contains("input") && u.did.get(u.did.size() - 1).equals("03/0d"), "over USB: " + u.did);
        Fake e = new Fake(PadProto.PRO2, true); e.l.connected(e.now); e.run(45); byte[] wrong = new byte[8]; e.l.reply(wrong, 8, e.now); e.l.reply(null, 0, e.now); e.l.reply(new byte[3], 3, e.now); e.run(1000); check(e.l.isReady(), "garbled answers do not disturb it");
    }
    /* what the first try with a real controller could not tell: where a start stops */
    private static void robust() {
        Fake a = new Fake(PadProto.GAMECUBE, true); a.dumb = true; a.l.connected(a.now); a.run(300);
        check(a.did.contains("input") && !a.l.isReady() && a.noted("first report") && a.l.stage().startsWith("Reading"), "it answers no command: its input is on all the same, before the first one: " + a.did);
        a.send(PadProto.A); check(a.l.state.raw == PadProto.A, "and is read meanwhile"); a.run(12000); check(a.l.isReady() && a.noted("not answered") && a.noted("it answered no command"), "then it plays, and the log says what was missing");
        Fake m = new Fake(PadProto.GAMECUBE, true); m.deafMtu = true; m.l.connected(m.now); m.run(4000); check(m.l.isReady() && m.noted("MTU: no answer"), "Android says nothing about the MTU (a link somebody else holds already): it goes on within seconds: " + m.l.stage());
        Fake s = new Fake(PadProto.GAMECUBE, true).serial("HEJ71001123456"); s.l.connected(s.now); s.run(1000); boolean leak = false; for (String n : s.notes) leak |= n.contains("HEJ7") || n.toLowerCase().contains("48454a37");
        check(s.l.isReady() && "HEJ71001123456".equals(s.l.serial()) && !leak, "the serial number is read and never in the log");
        Fake x = new Fake(PadProto.PRO2, true); x.side = 0; x.l.connected(x.now); x.run(200); check(x.noted("given up at DISCOVER"), "where it stopped: " + x.notes);
        Fake c = new Fake(PadProto.GAMECUBE, true); check(c.l.stage().equals("Connecting"), "for the screen: connecting"); c.l.connected(c.now); c.run(1000); check(c.l.stage().equals("Ready"), "ready");
        Fake z = new Fake(PadProto.GAMECUBE, true); z.onlyOne = true; z.l.connected(z.now); z.run(4000); check(z.l.isReady() && !z.other.isEmpty() && !z.other.contains(0), "features and lights go with 1 over Bluetooth, whatever the flash reads needed: " + z.other);
        Fake u = new Fake(PadProto.PRO2, false); u.l.connected(u.now); u.run(1500); check(!u.other.contains(1), "by cable 0");
    }
    /* the third byte of a command: the sources do not agree on it */
    private static void third() {
        Fake a = new Fake(PadProto.GAMECUBE, true); a.l.connected(a.now); a.run(1000); check(a.l.isReady() && !a.third.contains(1), "0 is answered: 1 is never tried");
        Fake b = new Fake(PadProto.GAMECUBE, true); b.onlyOne = true; b.l.connected(b.now); b.run(4000);
        check(b.l.isReady() && b.l.decoder.first.cx == 2000 && b.l.decoder.second.cx == 2010 && b.l.decoder.zeroL == 40, "only 1 is answered: the calibration is read all the same: " + b.third);
        check(b.third.equals(Arrays.asList(0, 0, 0, 1, 1, 1, 1, 1)), "three times 0, then 1 for all: " + b.third);
        Fake d = new Fake(PadProto.GAMECUBE, true); d.onlyOne = true; d.lose = 2; d.l.connected(d.now); d.run(6000);
        check(d.l.isReady() && d.l.decoder.first.cx == 2000 && d.l.decoder.zeroL == 40, "two lost writes right after the change to 1: tried again, the calibration is read: " + d.third);
        for (int lost = 1; lost < 3; lost++) { Fake e = new Fake(PadProto.GAMECUBE, true); e.lose = lost; e.l.connected(e.now); e.run(4000); check(e.l.isReady() && e.l.decoder.first.cx == 2000 && !e.third.contains(1), lost + " lost at the start: the same is asked again: " + e.third); }
        Fake c = new Fake(PadProto.PRO2, true); c.dumb = true; c.l.connected(c.now); c.run(12000); check(c.l.isReady() && Collections.frequency(c.third, 1) == 3, "no answer at all: 1 had its three tries too: " + c.third);
        Fake u = new Fake(PadProto.PRO2, false); u.dumb = true; u.l.connected(u.now); u.run(12000); check(!u.third.contains(1), "over USB it is 0 and stays 0");
    }
    private static void rest() {
        for (int at : new int[] {25, 30, 36, 38, 40, 44, 60}) {
            PadProto.Decoder d = new PadProto.Decoder(PadProto.GAMECUBE); PadProto.State s = new PadProto.State(); boolean still = true;
            for (int i = 1; i < 200; i++) { d.decode(report(i, 0, 2048, 2048, 2048, 2048, at + i % 3, at + 2 - i % 3), 0, 63, s); if (i > 8 || at < 50) still &= s.lt == -32768 && s.rt == -32768; }
            check(still, "no calibration, the triggers rest at " + at + ": no pull"); d.decode(report(300, 0, 2048, 2048, 2048, 2048, 240, 240), 0, 63, s); check(s.lt == PadProto.PULLED && s.rt == PadProto.PULLED, "a full pull is full");
        }
        PadProto.Decoder d = new PadProto.Decoder(PadProto.GAMECUBE); PadProto.State s = new PadProto.State();
        for (int i = 1; i < 30; i++) d.decode(report(i, 0, 2048, 2048, 2048, 2048, 200, 38), 0, 63, s); check(s.lt > PadProto.PULLED - 4000 && s.rt == -32768, "one is held while it connects: it is not learnt as the rest"); for (int i = 30; i < 60; i++) d.decode(report(i, 0, 2048, 2048, 2048, 2048, 38, 38), 0, 63, s); check(s.lt == -32768 && d.zeroL == 38, "learnt once it is let go");
        PadProto.Decoder e = new PadProto.Decoder(PadProto.GAMECUBE); e.triggers(new byte[] {(byte) 255, (byte) 255}, 0); e.triggers(new byte[] {33, 34}, 0); for (int i = 1; i < 30; i++) e.decode(report(i, 0, 2048, 2048, 2048, 2048, 38, 38), 0, 63, s); check(e.zeroL == 33 && e.zeroR == 34, "the controller's own values are kept");
    }
    /* the app is not on the screen: nothing is listened to, and the controller stays */
    private static void paused() {
        Fake f = new Fake(PadProto.GAMECUBE, true); check(!f.l.pause(true, f.now) && f.listening.isEmpty(), "not while it is being connected"); f.l.connected(f.now); f.run(1000);
        f.send(PadProto.A); check(f.l.pause(true, f.now) && f.l.state.resting() && f.listening.equals(Arrays.asList(false)), "away with A held: let go, the reports are switched off");
        check(!f.send(PadProto.B) && f.l.state.resting(), "one that was still on its way is not used"); f.noInput = true; f.run(60000); check(f.l.isReady() && f.lostN == 0, "a minute without a report is no loss then");
        f.l.pause(false, f.now); f.noInput = false; check(f.listening.equals(Arrays.asList(false, true)) && f.send(PadProto.B) && f.l.state.raw == PadProto.B, "back: it plays at once");
        f.l.pause(true, f.now); f.l.dropped("test"); check(f.lostN == 1 && f.l.isClosed(), "a real loss is still heard of");
    }
    private static void silent() {
        Fake f = new Fake(PadProto.GAMECUBE, true); f.l.connected(f.now); f.run(1000); f.run(60000); check(f.l.isReady() && f.lostN == 0, "it lies still for a minute and reports: it stays");
        f.noInput = true; f.run(5000); check(f.l.isReady() && f.l.state.resting(), "silent for 5 s: let go, still there"); f.noInput = false; f.run(500); f.noInput = true; f.run(5000); check(f.l.isReady(), "it spoke in between"); f.run(3000);
        check(f.l.isClosed() && f.lostN == 1 && f.closed == 1, "silent for 7 to 8 s: given up, once: " + f.why);
        Fake s = new Fake(PadProto.GAMECUBE, true); s.l.connected(s.now); s.run(1000); s.now += 3600000; s.l.tick(s.now); s.now += 15; s.l.tick(s.now); check(s.l.isReady(), "the tablet slept for an hour: that was not the controller's silence"); s.run(1000); check(s.l.isReady() && s.lostN == 0, "it goes on");
        Fake u = new Fake(PadProto.PRO2, false); u.l.connected(u.now); u.run(1500); u.noInput = true; u.run(8000); check(u.l.isClosed() && u.lostN == 1, "on a cable the same");
    }
    /* a channel that is not there is no "busy" */
    private static void channels() {
        Fake a = new Fake(PadProto.GAMECUBE, true); a.none.add(PadProto.REPLY); a.dumb = true; a.l.connected(a.now); a.run(6500); check(a.l.isReady() && a.lostN == 0 && !a.did.contains("answers"), "no channel for answers: it plays without: " + a.why);
        Fake b = new Fake(PadProto.GAMECUBE, true); b.none.add(PadProto.INPUT); b.l.connected(b.now); b.run(3000); check(b.l.isClosed() && b.lostN == 1 && b.why.contains("no channel"), "no channel for its input: given up at once: " + b.why);
    }
    private static void rate() {
        PadRate r = new PadRate(); long t = 1000; boolean asked = false, w = false;
        for (int i = 0; i < 670; i++) { r.report(t); w |= r.window(t); asked |= r.askAgain(t); t += i == 300 ? 120 : 15; }
        check(w && r.perSecond >= 64 && r.perSecond <= 67 && r.longest == 120, "rate and longest pause: " + r.perSecond + ", " + r.longest); check(!asked, "15 ms is good");
        for (int i = 0; i < 80; i++) { r.report(t); asked |= r.askAgain(t); t += 45; } check(asked, "45 ms: ask again"); int n = 0; for (int i = 0; i < 300; i++) { r.report(t); if (r.askAgain(t)) n++; t += 45; } check(n <= 1, "not all the time");
    }
    private static void book() {
        PadBook b = PadBook.parse("pad AA:BB:CC:DD:EE:01 1\npad aa:bb:cc:dd:ee:01 2\npad aa:bb:cc:dd:ee:02 1\npad x 3\npad AA:BB:CC:DD:EE:03 0\npad AA:BB:CC:DD:EE:03 99999999999\nnonsense\r\npad AA:BB:CC:DD:EE:04 3\r\n");
        check(b.text().equals("pad AA:BB:CC:DD:EE:01 1\npad AA:BB:CC:DD:EE:04 3\n"), "only what it understands, nothing twice: " + b.text());
        check(b.entry("aa:bb:cc:dd:ee:04").number == 3 && b.entry("AA:BB:CC:DD:EE:05").number == 2 && b.entry("AA:BB:CC:DD:EE:06").number == 4, "a controller keeps its number, a new one gets a free one");
        check(PadBook.parse(b.text()).text().equals(b.text()) && b.pads.get(0).name().equals("GameCube Controller") && b.pads.get(1).name().equals("GameCube Controller 3"), "written and read again");
        for (int i = 0; i < 40; i++) b.entry(String.format("AA:BB:CC:DD:FF:%02X", i));
        check(b.pads.size() == PadBook.MAX && PadBook.parse(b.text()).pads.size() == PadBook.MAX && b.find("AA:BB:CC:DD:EE:01") == null, "full: the oldest goes");
        check(PadBook.parse(null).pads.isEmpty() && PadBook.parse("").text().isEmpty(), "no file");
    }
    private static PadSearch.Mode mode(PadSearch s, long t, int missing, boolean others, boolean none) { return s.mode(t, missing, false, others, none); }
    private static void search() {
        PadSearch s = new PadSearch(); long t = 5000;
        final PadSearch.Mode no = PadSearch.Mode.NONE, quiet = PadSearch.Mode.QUIET, normal = PadSearch.Mode.NORMAL, fast = PadSearch.Mode.FAST;
        check(mode(s, t, 1, false, false) == no && mode(s, t, 0, false, true) == no, "nothing to look for"); s.lookFor(t);
        check(mode(s, t, 1, false, false) == normal && mode(s, t, 0, false, true) == no && s.mode(t, 1, true, false, true) == no, "a known one is missing; not while one connects"); check(mode(s, t, 1, true, false) == quiet, "somebody plays over the same radio: gently from the start");
        check(mode(s, t + PadSearch.LOOK_MS, 1, false, false) == quiet && mode(s, t + PadSearch.QUIET_MS - 1, 1, true, false) == quiet, "after two minutes gently"); check(mode(s, t + PadSearch.QUIET_MS, 1, true, false) == no && s.late(t + PadSearch.QUIET_MS), "after a quarter of an hour not at all while others play");
        check(mode(s, t + 5 * PadSearch.QUIET_MS, 1, false, true) == quiet, "but as long as there is no controller at all"); check(mode(s, t + 1500000, 1, false, false) == no, "25 minutes of preparation"); s.lookFor(t + 1500000); check(mode(s, t + 1500000, 1, false, false) == normal, "the game begins: again");
        s.ask(true); check(mode(s, t + 9999999, 0, true, false) == fast, "the user asks: until he closes it"); s.ask(false); check(PadSearch.RENEW_MS < 300000, "begun anew before Android turns it down (5 minutes on the tablet)"); s = new PadSearch();
        s.ask(true);
        check(s.take(1, true, false) && !s.take(1, false, true) && !s.take(0, true, true), "only with SYNC, only ours"); s.ask(false); check(!s.take(1, true, false) && s.take(1, true, true), "an unknown one only while the user asks");
        s.ask(true); check(s.unfiltered() && s.refusal(1, true, false) == null && s.refusal(1, false, true).contains("SYNC") && s.refusal(0, true, true) != null, "the screen is open: no filter; why an advert is not taken");
        s.ask(false); check(!s.unfiltered() && s.refusal(1, true, false).contains("closed") && s.refusal(1, true, true) == null, "closed: a filter, and only the remembered ones");
        check(s.mayTry("a", t), "nothing failed yet"); s.failed("a", t); check(!s.mayTry("a", t + 1900) && s.mayTry("a", t + 2000) && s.mayTry("b", t), "a failed connection is tried again after 2 s; others at once");
        s.failed("a", t + 2000); check(!s.mayTry("a", t + 5900) && s.mayTry("a", t + 6000), "then 4 s"); s.failed("a", t + 6000); s.failed("a", t + 14000); s.failed("a", t + 22000); check(!s.mayTry("a", t + 29900) && s.mayTry("a", t + 30000), "never more than 8 s");
        s.worked("a"); s.failed("a", t + 40000); check(s.mayTry("a", t + 42000), "it worked in between: from 2 s again");
        PadSearch w = new PadSearch(); check(!w.adopts(t) && w.startIn(t) == 0, "nothing to take over before the start"); w.lookFor(t); check(w.adopts(t + PadSearch.ADOPT_MS - 1) && !w.adopts(t + PadSearch.ADOPT_MS), "the game takes a connected controller over right after its start");
        for (int i = 0; i < 4; i++) w.mayStart(t + i); check(w.startIn(t + 10000) == 22000 && w.startIn(t + 40000) == 0, "how long until Android takes another start");
        int n = 0; for (int i = 0; i < 30; i++) if (s.mayStart(t + i * 1000)) n++; check(n == 4, "Android's limit of starts"); check(s.mayStart(t + 32000), "later again");
        check(s.open("a") == 0 && s.open("b") == 1 && s.open("a") == 0, "gamepads"); s.free(0); check(s.open("c") == 2, "another one leaves a's alone"); check(s.open("a") == 0, "a gets its own again"); for (int i = 0; i < 5; i++) s.open("x" + i); check(s.full() && s.open("y") == -1, "eight"); s.free(3); check(s.open("y") == 3, "one is free again"); s.free(-1); s.free(99);
    }
    /** The battery: PadCharge. Measured values of joycon2android, a slow discharge, a rumble, charging, the other process. */
    static void charge() {
        int[][] m = {{2390, 0}, {2804, 1}, {3090, 5}, {3135, 12}, {3178, 20}, {3242, 40}, {3279, 50}, {3503, 80}, {3685, 100}, {4100, 100}, {2100, 0}};
        for (int[] x : m) check(PadCharge.percent(x[0]) == x[1], "battery: " + x[0] + " mV is " + x[1] + " %, not " + PadCharge.percent(x[0]));
        for (int v = 2390; v < 3800; v++) check(PadCharge.percent(v) <= PadCharge.percent(v + 1), "battery: more voltage is never less");
        for (int v : new int[] {0, 1999, 5001, 65535}) check(PadCharge.percent(v) == -1, "battery: " + v + " is no voltage of a battery");
        PadCharge c = new PadCharge(); long t = 1000;
        check(c.shown() == -1 && c.low() == -1 && PadCharge.words(-1).isEmpty() && PadCharge.words(80).equals(", battery 80 %"), "battery: unknown at first, and the words");
        for (int i = 0; i < 7; i++, t += 250) c.look(3300, t);
        check(c.shown() == -1, "battery: not after less than 2 s"); check(c.look(3300, t) && c.shown() == 53, "battery: then it is shown"); t += 250;
        check(!c.look(3000, t - 100) && !c.look(0, t), "battery: too early, or no voltage: nothing");
        for (int i = 0; i < 400; i++, t += 250) { check(!c.look(3300 + i % 5 * 3 - 6 - (i % 40 < 6 ? 60 : 0), t) && c.low() == -1, "battery: noise and rumble change nothing"); }
        /* 26 h in short: down by 1 mV every 5 s. Said at 20 and at 10, each once, and what is said is what is shown */
        c = new PadCharge(); List<Integer> said = new ArrayList<>(); int before = 101; boolean down = true;
        for (int mv = 3400; mv > 2390; mv--) for (int i = 0; i < 20; i++, t += 250) { c.look(mv, t); int p = c.low(); if (p >= 0) { said.add(p); check(p == c.shown(), "battery: the notice and the menu agree"); } if (c.shown() >= 0) { down &= c.shown() <= before; before = c.shown(); } }
        check(said.size() == 2 && said.get(0) == 20 && said.get(1) <= 10 && said.get(1) >= 9, "battery: said at 20 and 10: " + said); check(down && before <= 1, "battery: only down, to the end: " + before);
        /* charged a little, then a lot, then empty again */
        for (int i = 0; i < 80; i++, t += 250) { c.look(3178, t); check(c.low() == -1, "battery: 20 on the way up is no news"); }
        for (int i = 0; i < 80; i++, t += 250) { c.look(3130, t); int p = c.low(); if (p >= 0) said.add(p); } check(said.size() == 3 && said.get(2) <= 10, "battery: 10 again after 20: " + said);
        for (int i = 0; i < 80; i++, t += 250) { c.look(3400, t); check(c.low() == -1, "battery: charged"); }
        for (int i = 0; i < 80; i++, t += 250) { c.look(3170, t); int p = c.low(); if (p >= 0) said.add(p); } check(said.size() == 4 && said.get(3) > 10 && said.get(3) <= 20, "battery: 20 again after charging: " + said);
        /* it is nearly empty from the start: one notice, not two */
        c = new PadCharge(); int n = 0; for (int i = 0; i < 200; i++, t += 250) { c.look(3050, t); if (c.low() >= 0) n++; } check(n == 1 && c.shown() == 4, "battery: empty from the start is said once: " + n);
        c.pause(); check(c.shown() == 4 && !c.look(3600, t += 250) && c.shown() == 4 && c.low() == -1, "battery: after a pause the old value stays until there are new ones");
        for (int i = 0; i < 8; i++, t += 250) c.look(3600, t); check(c.shown() > 90, "battery: and then the new one counts: " + c.shown());
    }

    public static void main(String[] args) throws Exception {
        charge(); adverts(); commands(); sticks(); triggers(); reports(); rumble(); link(); robust(); third(); rest(); paused(); silent(); channels(); rate(); book(); search();
        System.out.println("java: " + pass + " checks passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
