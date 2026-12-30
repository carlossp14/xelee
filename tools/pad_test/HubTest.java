/* SPDX-License-Identifier: GPL-3.0-or-later */
import android.app.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.os.*;
import android.util.Log;
import android.view.InputDevice;

import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;

/** The real PadService, PadHub, PadBle, PadLink and PadClient against a played Android with the app's three processes (the start
 *  screen, the game, ":pads"; each a class loader) and played controllers. One case a run: run.sh. */
public class HubTest {
    static int bad;
    static URL[] classes;
    static BluetoothDevice a, b;
    static final Application app = new Application();
    static Proc menu, game, pads;

    static final class Proc {
        final String name; final Activity act = new Activity(app); final Function<Object[], Object> door;
        volatile boolean dead;
        @SuppressWarnings("unchecked") Proc(String name) {
            this.name = name;
            try { door = (Function<Object[], Object>) new URLClassLoader(classes, HubTest.class.getClassLoader()) { @Override public String toString() { return name; } }.loadClass("dev.melee.pad.Door").getDeclaredConstructor().newInstance(); }
            catch (ReflectiveOperationException e) { throw new Error(e); }
        }
        Object call(Object... x) { return door.apply(x); }
        int n(Object... x) { return (Integer) call(x); }
        /** a screen comes up in it */
        Proc up(boolean game) { call("start", act, game); call("seen", true); return this; }
        /** Android ends it, or it ends itself without a word */
        void kill() { dead = true; Handler.frozen.add(name); Binder.kill(name); Context.dead(door.getClass().getClassLoader()); }
        boolean plays() { int r = n("reports", 0); z(300); return n("reports", 0) > r + 5; }
        boolean says(int status, String part) { return n("status") == status && ((String) call("text")).contains(part); }
    }
    /* Android's side of the service: one process for it, started when somebody is bound, again when it dies */
    static final List<ServiceConnection> bound = new ArrayList<>();
    static IBinder door;
    static synchronized void serve() {
        if (pads == null) {
            pads = new Proc(":pads" + (++born == 1 ? "" : " " + born));
            Service s = (Service) pads.call("service"); s.app = app; s.onCreate(); door = s.onBind(null);
        }
    }
    static int born;
    static void main(Runnable r, int ms) { new Handler(Looper.getMainLooper()).postDelayed(r, ms); }
    static { Context.services = new Context.Services() {
        public void bind(ServiceConnection c) { synchronized (HubTest.class) { bound.add(c); } main(() -> { serve(); if (bound.contains(c)) c.onServiceConnected(null, door); }, 40); }
        public void unbind(ServiceConnection c) { synchronized (HubTest.class) { bound.remove(c); } }
    }; }
    static void killPads() {
        for (BluetoothDevice d : BluetoothDevice.ALL) for (BluetoothGatt g : new ArrayList<>(d.clients)) if (g.proc.equals(pads.name)) g.close();
        pads.kill(); pads = null;
        for (ServiceConnection c : new ArrayList<>(bound)) main(() -> { c.onServiceDisconnected(null); main(() -> { serve(); if (bound.contains(c)) c.onServiceConnected(null, door); }, 300); }, 5);
    }

    static void z(int ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { throw new RuntimeException(e); } }
    static boolean until(int ms, BooleanSupplier s) { for (long end = System.currentTimeMillis() + ms; System.currentTimeMillis() < end; z(10)) if (s.getAsBoolean()) return true; return s.getAsBoolean(); }
    static void check(boolean ok, String s) { if (!ok) { bad++; Proc p = game != null ? game : menu; System.out.println("FAILED: " + s + "\n   " + (p == null ? "" : p.call("status") + " " + p.call("text"))); } }
    static void soon(int ms, BooleanSupplier s, String what) { check(until(ms, s), what); }
    static int logged(String s) { int n = 0; for (String l : Log.ALL) if (l.contains(s)) n++; return n; }
    static String book() { try { return Files.readString(Context.files.toPath().resolve("controllers.txt")); } catch (java.io.IOException e) { return ""; } }
    static void radio(boolean on) { BluetoothAdapter.on = on; app.sendBroadcast(new Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, on ? 12 : 13)); }
    static void connected() {
        try { Files.writeString(Context.files.toPath().resolve("controllers.txt"), "pad AA:BB:CC:DD:EE:01 1\n"); } catch (java.io.IOException e) { throw new RuntimeException(e); }
        menu = new Proc("menu").up(false); a.sync = true;
        soon(5000, () -> menu.n("open") == 1, "a remembered one connects by itself while SYNC is held"); a.sync = false;
    }
    /** Play: the game's screen is up before the start screen's is gone, whose process stays a while */
    static void play() { game = new Proc("game").up(true); z(150); menu.call("seen", false); menu.call("end"); }
    static boolean gets(Proc p, int button) { a.buttons = 0; if (!until(500, () -> p.n("buttons", 0) == 0)) return false; a.buttons = 2; boolean ok = until(500, () -> p.n("buttons", 0) != 0); a.buttons = 0; return ok; }

    public static void main(String[] v) throws Exception {
        classes = new URL[] {Paths.get(v[2]).toUri().toURL()};
        Context.files = Files.createTempDirectory(Paths.get(v[1]), "f").toFile();
        a = new BluetoothDevice("AA:BB:CC:DD:EE:01", "HEJ71001123456"); b = new BluetoothDevice("AA:BB:CC:DD:EE:02", "HEJ71001123457"); BluetoothDevice.T0 = System.currentTimeMillis();
        AlarmManager.ring = i -> { if (pads != null) pads.call("alarm", app, i); };
        switch (v[0]) {
            case "first":                                           /* never used here: permission, search, SYNC, lights, motor, lost, SYNC again */
                Context.allowed = false; menu = new Proc("menu").up(false); a.sync = true;
                soon(1000, () -> menu.says(0, "Xelee may use nearby devices"), "says that Android will ask"); z(1500);
                check(menu.act.did.isEmpty() && BluetoothLeScanner.running() == 0 && a.tries == 0, "nothing is asked for and nothing connects before the button is pressed");
                menu.call("press"); soon(1000, () -> menu.act.did.equals(List.of("permissions 23248")), "pressed: Android is asked for the permission " + menu.act.did);
                Context.allowed = true; check((Boolean) menu.call("answer", 0x5AD0, new int[] {0, 0}) && !(Boolean) menu.call("answer", 1, new int[] {0}), "only our own answer is taken");
                soon(5000, () -> menu.says(3, "GameCube Controller is connected"), "allowed: it searches and connects");
                check(menu.n("open") == 1 && menu.n("number", 0) == 1 && book().equals("pad AA:BB:CC:DD:EE:01 1\n"), "it is a gamepad and remembered: " + book());
                soon(1000, () -> BluetoothLeScanner.running() == 0, "the search is over"); check(logged("GameCube Controller connected") == 1, "a toast"); check(menu.plays(), "reports come");
                soon(4000, () -> menu.n("battery") == 53, "its battery is shown: " + menu.n("battery"));
                a.buttons = 8 | 0x40; int one = 0; soon(500, () -> menu.n("buttons", 0) != 0, "buttons arrive"); a.buttons = 0; soon(500, () -> menu.n("buttons", 0) == 0, "and are let go");
                menu.call("want", 0, 1L << 32 | 65535); soon(500, () -> a.motor == 1 && a.light == 1, "player 1: its light; the motor runs"); menu.call("want", 0, 1L << 32); soon(500, () -> a.motor == 2, "and stops");
                menu.call("want", 0, 2L << 32); soon(500, () -> a.light == 3, "player 2: two lights");
                a.sync = false; a.buttons = 8; z(100); a.lost(); soon(1000, () -> menu.n("open") == 0 && menu.n("buttons", 0) == 0, "switched off with a button held: gone and released"); soon(1000, () -> menu.says(0, "was lost"), "it says so"); a.buttons = 0;
                a.sync = true; soon(6000, () -> menu.n("open") == 1 && menu.says(3, "connected"), "SYNC again: it connects without the button"); check(menu.n("number", 0) == 1 && menu.act.did.size() == 1, "as the same one, nobody is asked again");
                break;
            case "refused":
                Context.allowed = false; menu = new Proc("menu").up(false); z(300); menu.act.rationale = false; menu.call("press"); soon(1000, () -> menu.act.did.size() == 1, "asked"); menu.act.rationale = true; z(600); menu.call("answer", 0x5AD0, new int[] {-1, -1});
                menu.call("press"); z(300); if (menu.act.did.size() < 2) menu.call("press"); soon(1000, () -> menu.act.did.size() == 2, "asked a second time " + menu.act.did); menu.act.rationale = false; z(600); menu.call("answer", 0x5AD0, new int[] {-1, -1});
                soon(1000, () -> menu.says(4, "open Android's settings"), "refused for good: it says where"); menu.call("press"); soon(1000, () -> menu.act.did.contains("app settings"), "and opens it " + menu.act.did);
                break;
            case "off":                                             /* Bluetooth is off, then switched off while playing */
                BluetoothAdapter.on = false; menu = new Proc("menu").up(false); soon(1000, () -> menu.says(0, "Bluetooth is off"), "it says so"); menu.call("press"); soon(1000, () -> menu.act.did.equals(List.of("enable")), "Android is asked to switch it on"); a.sync = true; radio(true);
                soon(5000, () -> menu.n("open") == 1, "on: it connects"); a.sync = false; radio(false); soon(1000, () -> menu.n("open") == 0, "switched off: gone"); a.lost(); radio(true); a.sync = true; soon(8000, () -> menu.n("open") == 1, "on again: back");
                break;
            case "play":                                            /* start screen, game, start screen: one SYNC */
                connected(); menu.call("want", 0, 1L << 32); soon(500, () -> a.light == 1, "its light"); play();
                soon(1000, () -> game.n("open") == 1 && game.plays(), "the game has it"); check(menu.n("open") == 0, "the start screen has not"); check(gets(game, 8), "its buttons arrive in the game"); check(a.light == 1, "its light stayed on");
                game.call("want", 0, 1L << 32 | 65535); soon(500, () -> a.motor == 1, "the game's rumble");
                menu.kill(); z(300); check(game.plays(), "the start screen's process ends: nothing happens");
                game.kill(); Proc g = game; game = null; soon(1000, () -> a.motor == 2, "the game ends without a word: the motor stops"); z(1500); menu = new Proc("menu 2").up(false);
                soon(1500, () -> menu.n("open") == 1 && menu.plays(), "the start screen has it again"); check(a.drops == 0 && a.tries == 1, "it was connected once, and never hung up"); check(gets(menu, 8), "and can be worked with it");
                break;
            case "gap":                                             /* the game takes long to come, longer than the pause */
                connected(); menu.call("seen", false); menu.call("end"); menu.kill(); z(5000); check(a.clients.size() == 1 && logged("not listened to") == 1, "nobody is there: connected, and quiet");
                game = new Proc("game").up(true); soon(1000, () -> game.n("open") == 1 && game.plays(), "the game comes: it plays"); check(a.drops == 0 && a.tries == 1, "the same connection");
                break;
            case "away":                                            /* five minutes after the app left the screen, frozen, and the glasses asleep */
                connected(); play(); soon(1000, () -> game.n("open") == 1, "in the game"); PowerManager.on = false; game.call("seen", false); z(4000);
                check(a.clients.size() == 1, "left: still connected"); Handler.frozen.addAll(List.of("game", ":pads")); SystemClock.skip += 200000; z(500); check(a.drops == 0, "3 minutes later too");
                SystemClock.skip += 101000; soon(3000, () -> a.drops == 1, "five minutes: let go, though Android had frozen it"); a.sync = true; z(1500); check(a.tries == 1, "nobody is here: it is not searched for");
                Handler.frozen.clear(); PowerManager.on = true; game.call("seen", true); soon(5000, () -> game.n("open") == 1 && game.plays(), "back, SYNC: it plays again");
                break;
            case "back":                                            /* gone for less than that */
                connected(); play(); z(300); PowerManager.on = false; game.call("seen", false); z(4000); Handler.frozen.addAll(List.of("game", ":pads")); SystemClock.skip += 120000; z(300); Handler.frozen.clear(); PowerManager.on = true; game.call("seen", true);
                soon(1000, () -> game.n("open") == 1 && game.plays(), "two minutes later: it plays at once"); check(a.drops == 0 && a.tries == 1, "the same connection"); SystemClock.skip += 400000; z(1500); check(a.drops == 0, "and no old alarm ends it");
                break;
            case "crash":                                           /* the process with the connection dies */
                connected(); play(); soon(1000, () -> game.n("open") == 1, "in the game"); a.buttons = 8; soon(500, () -> game.n("buttons", 0) != 0, "a button is held"); killPads(); a.buttons = 0;
                soon(1000, () -> game.n("open") == 0 && game.n("buttons", 0) == 0, "gone, nothing stays held"); check(game.n("status") != 3, "and nobody says it is connected"); a.sync = true; soon(6000, () -> game.n("open") == 1 && game.plays(), "Android starts it again; SYNC: it plays"); check(game.n("number", 0) == 1, "as the same one");
                break;
            case "battery":
                connected(); a.mv = 3170; soon(20000, () -> menu.n("battery") <= 20 && menu.n("battery") > 0, "the start screen shows it: " + menu.n("battery")); z(500); check(logged("SIGN") == 0 && logged("TOAST") == 1, "no sign there");
                play(); soon(20000, () -> ((String) game.call("sign")).matches("GameCube Controller, battery (1[0-9]|20) %"), "the game shows a sign at 20 %: " + game.call("sign")); a.mv = 3100; soon(20000, () -> ((String) game.call("sign")).matches("GameCube Controller, battery ([5-9]|10) %"), "and at 10 %: " + game.call("sign"));
                int signs = logged("SIGN"); z(4000); check(logged("SIGN") == signs, "each once");
                break;
            case "lost":                                            /* switched off in a fight */
                connected(); play(); z(300); a.lost(); soon(1000, () -> game.n("open") == 0, "gone"); soon(500, () -> ((String) game.call("sign")).contains("Hold SYNC"), "the game says what to do"); a.sync = true; soon(6000, () -> game.n("open") == 1, "SYNC: back, in the game"); soon(500, () -> ((String) game.call("sign")).endsWith("connected"), "and says so");
                break;
            case "xbox":                                            /* another controller plays: nothing is asked for, searched for or connected */
                InputDevice.g1 = true; menu = new Proc("menu").up(false); play(); a.sync = true; z(3000); check(menu.act.did.isEmpty() && game.act.did.isEmpty() && BluetoothLeScanner.running() == 0 && BluetoothLeScanner.starts.isEmpty() && a.tries == 0, "never used here: Bluetooth is left alone");
                break;
            case "two":
                connected(); menu.call("press"); b.slow = 1500; b.sync = true; soon(3000, () -> menu.says(2, "found"), "the second one is being connected"); check(menu.plays(), "the first one plays meanwhile"); soon(6000, () -> menu.n("open") == 2, "two"); play(); soon(1000, () -> game.n("open") == 2 && game.n("number", 0) == 1 && game.n("number", 1) == 2, "both go to the game, in their places");
                b.sync = false; b.lost(); soon(1000, () -> game.n("open") == 1, "one is lost"); check(game.plays(), "the other one plays on");
                break;
            case "retry":                                           /* the connection fails at first */
                menu = new Proc("menu").up(false); menu.call("press"); a.refuses = a.sync = true; soon(5000, () -> menu.says(1, "status 133") && a.tries >= 1, "it says why and what to do"); z(600); check(a.tries == 1, "not again at once"); a.refuses = false; soon(9000, () -> menu.n("open") == 1, "tried again while SYNC is held");
                break;
            case "flat":                                            /* the build without a headset: one process for both */
                connected(); menu.call("game", true); check(menu.plays(), "it plays on"); a.mv = 3100; soon(20000, () -> logged("battery 5 %") + logged("battery 6 %") > 0, "and tells of the battery");
                break;
            default: throw new Error(v[0]);
        }
        check(Handler.thrown.get() == 0, "nothing was thrown that would have ended the game"); List<Long> at = BluetoothLeScanner.starts; for (int i = 5; i < at.size(); i++) check(at.get(i) - at.get(i - 5) >= 30000, "never six searches in 30 s: Android would go deaf");
        check(BluetoothDevice.secret == 0, "the pairing command is never sent");
        int leaks = 0; for (String l : Log.ALL) { String u = l.toUpperCase(); if (!u.contains("[BT]") && (u.contains("AA:BB") || u.contains("EE:0") || u.contains("HEJ7") || u.contains("48454A") || u.contains("ABABAB"))) leaks++; }
        check(leaks == 0, "no address and no serial number in the log"); check(logged("from a client") + logged("from the service") == 0, "every message is understood");
        if (bad > 0) for (String l : Log.ALL) System.out.println(l);
        System.exit(bad > 0 ? 1 : 0);
    }
}
