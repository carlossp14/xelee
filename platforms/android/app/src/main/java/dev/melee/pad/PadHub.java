/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The wireless GameCube controllers of the Switch 2, over Bluetooth LE: looks for them, connects them, and gives them to whichever
 * of the app's screens is in front (PadClient): the start screen or the game, each a process of its own. It lives in a third one
 * (PadService), so the controller simply stays when the one ends and the other begins. Made from the PadHub of the same author's
 * Android port of Dusklight, which is one process.
 *
 * Everything but the reports themselves runs on one thread, "pads". The state below belongs to it, or is guarded by LOCK.
 * No address and no serial number is ever written to the log.
 */
@SuppressLint("MissingPermission")                                  /* problem() is asked first, and SecurityException is caught */
final class PadHub {
    private PadHub() {}
    private static final String TAG = "Pads";
    private static final int FAST_MS = 15, SLOW_MS = 200, LOOK_MS = 500;
    /* The app has left the screen. After PAUSE_MS the reports are switched off on the glasses' side (PadLink.pause: Android kills a
     * sleeping process that is sent 100 reports a second); the controller stays connected. After AWAY_MS it is let go, so that its
     * battery is not emptied. Android freezes an app soon after it was left (6 to 56 s on the tablet this was first made for), so an alarm wakes
     * it for that. With the display on somebody may just be coming back: then it takes a second look after SURE_MS */
    private static final int AWAY_MS = 300000, PAUSE_MS = 3000, SURE_MS = 60000, LATE_MS = 120000, NEAR_MS = 10000;
    private static final int ASK_MS = 120000;                       /* the search from the start screen ends by itself */
    private static final int DEAF_MS = 6000, PASSING_MS = 3000, REPORT_MS = 5000, CHARGE_MS = 300000;
    /** what keeps the app from Bluetooth controllers */
    private enum Problem { NONE, NO_BLUETOOTH, NOT_ALLOWED, OFF, LOCATION_OFF }

    private static final Object START = new Object();               /* the start, once a process */
    private static final Object LOCK = new Object();
    private static final PadSearch search = new PadSearch();        /* LOCK */
    private static final List<Ble> ble = new ArrayList<>();         /* LOCK */
    private static PadBook book = new PadBook();                    /* LOCK */
    private static final class Ble { PadBle io; int slot; PadBook.Pad pad; volatile long out; final PadCharge charge = new PadCharge(); long chargeNoted; }      /* pad: null until a new one is ready; out: PadNative.out of the client in front */

    private static volatile boolean running;
    private static Context app;
    private static volatile Handler pads;
    private static BroadcastReceiver radio;
    private static volatile long awaySince = 1;                     /* 0 = one of its screens is to be seen */
    /* the app's screens that are there, the newest one last; written with LOCK held */
    private static final List<Client> clients = new ArrayList<>();
    private static volatile Client front;                           /* the last one that came to be seen: it gets the controllers */
    private static volatile boolean blocked;                        /* Android does not ask the user (any more): only its settings help */

    private static volatile ScanCallback scan;                      /* written on the pads thread */
    private static volatile int heard, ours;                        /* adverts since the search began: all, Nintendo's */
    private static volatile long scanRefusedAt;
    /* pads thread */
    private static PadSearch.Mode scanMode = PadSearch.Mode.NONE;
    private static boolean scanOpen, deaf;                          /* the search has no filter; without a filter nothing at all was heard: with one, then */
    private static long scanAt, reportAt, adoptAt, tickAt, awayFor, second, askEnd, lookAt, passingAt, cameAt;
    private static String notice = "", passing = "", told = "";     /* the last thing that happened; a controller that calls its console; what the screen has */
    private static final Set<String> adopted = new HashSet<>();
    private static final Map<String, Long> said = new HashMap<>();  /* adverts in the log, not each one */

    /** One of the app's screens. What it is told arrives in the order it was said. */
    private static final class Client implements IBinder.DeathRecipient {
        final IBinder to;
        volatile boolean seen, game;
        Client(IBinder to) { this.to = to; }
        @Override public void binderDied() { gone(to); }
        private void send(int code, Parcel p) {
            try { to.transact(code, p, null, IBinder.FLAG_ONEWAY); } catch (RemoteException e) { /* it is dead: binderDied comes */ } finally { p.recycle(); }
        }
        void open(int slot, int number) { Parcel p = Parcel.obtain(); p.writeInt(slot); p.writeInt(number); send(PadWire.OPEN, p); }
        void close(int slot) { Parcel p = Parcel.obtain(); p.writeInt(slot); send(PadWire.CLOSE, p); }
        void state(int slot, PadProto.State s) {
            Parcel p = Parcel.obtain();
            p.writeInt(slot); p.writeInt(s.buttons); p.writeInt(s.lx); p.writeInt(s.ly); p.writeInt(s.rx); p.writeInt(s.ry); p.writeInt(s.lt); p.writeInt(s.rt);
            send(PadWire.STATE, p);
        }
        void status(int status, String text, int battery) { Parcel p = Parcel.obtain(); p.writeInt(status); p.writeString(text); p.writeInt(battery); send(PadWire.STATUS, p); }
        void say(String text) { Parcel p = Parcel.obtain(); p.writeString(text); send(PadWire.SAY, p); }
        void ask(int what) { Parcel p = Parcel.obtain(); p.writeInt(what); send(PadWire.ASK, p); }
    }

    /* ---------------------------------------------------------------- for PadService */
    static void start(Context c) {
        synchronized (START) {
            if (running) return;
            app = c;
            HandlerThread t = new HandlerThread("pads", Process.THREAD_PRIORITY_URGENT_DISPLAY);
            t.start();
            Handler h = pads = new Handler(t.getLooper());
            awaySince = PadBle.now();
            synchronized (LOCK) { book = read(); search.ask(false); }
            running = true;
            watch(h);
            Log.i(TAG, "started: " + problem() + ", Android " + Build.VERSION.SDK_INT + ", " + book.pads.size() + " remembered");
            h.post(() -> tick(h));
        }
    }
    /* The rest comes on Android's threads, in the order each client said it, and is done on "pads" in that order */
    static void here(IBinder who, int as) { if (running) pads.post(() -> meet(who, as != 0, as == 2)); }
    static void gone(IBinder who) { if (running) pads.post(() -> leave(who)); }
    static void press(IBinder who) { if (running) pads.post(() -> { Client f = front; if (f != null && f.to.equals(who)) { lookAt = 0; pressed(); } }); }
    static void out(IBinder who, int slot, long out) {
        if (running) pads.post(() -> { Client f = front; if (f != null && f.to.equals(who)) for (Ble b : all()) if (b.slot == slot) b.out = out; });
    }
    static void answered(boolean ok, boolean notAgain) {
        if (!running) return;
        blocked = !ok && notAgain;
        pads.post(() -> { if (problem() != Problem.NOT_ALLOWED) ask(true); again(); });
    }
    private static Client client(IBinder who) { for (Client c : clients) if (c.to.equals(who)) return c; return null; }      /* LOCK held */
    private static void meet(IBinder who, boolean seen, boolean game) {
        synchronized (LOCK) {
            Client c = client(who);
            if (c == null) {
                c = new Client(who);
                try { who.linkToDeath(c, 0); } catch (RemoteException e) { return; }
                clients.add(c);
            }
            if (seen && !c.seen) { clients.remove(c); clients.add(c); }      /* the newest to be seen is in front */
            c.seen = seen; c.game = game;
        }
        choose();
    }
    private static void leave(IBinder who) {
        synchronized (LOCK) {
            Client c = client(who);
            if (c == null) return;
            clients.remove(c);
            c.seen = false;
            try { who.unlinkToDeath(c, 0); } catch (RuntimeException ignored) { }
        }
        choose();
    }
    /** Who gets the controllers now, and whether anybody is there to play. */
    private static void choose() {
        long now = PadBle.now();
        boolean came = false, left = false;
        synchronized (LOCK) {
            Client next = null, was = front;
            for (Client c : clients) if (c.seen) next = c;
            if (next != was) {
                front = null;                                       /* no report goes anywhere while they change hands */
                for (Ble b : ble) {
                    if (b.pad == null || !b.io.link.isReady()) continue;
                    if (was != null) was.close(b.slot);
                    b.out = 0;                                      /* the motor stops; the light stays until the new one has said something */
                    if (next != null) next.open(b.slot, b.pad.number);
                }
                front = next;
                told = "";
                lookAt = 0;
            }
            if (next != null && awaySince != 0) { awaySince = 0; came = true; }
            else if (next == null && awaySince == 0) { awaySince = now; left = true; }
        }
        if (came) {
            arm(0);
            second = 0;
            for (Ble b : all()) b.io.link.pause(false, now);
            again();
        }
        else if (left && !all().isEmpty()) arm(now + AWAY_MS);
        for (Ble b : all()) push(b.slot, b.io.link);                /* what is held now */
    }
    private static String[] permissions() {
        return Build.VERSION.SDK_INT >= 31 ? new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT} : new String[] {Manifest.permission.ACCESS_FINE_LOCATION};
    }
    private static Problem problem() {
        BluetoothManager m = bluetooth();
        BluetoothAdapter a = m == null ? null : m.getAdapter();
        if (a == null || !app.getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return Problem.NO_BLUETOOTH;
        for (String p : permissions()) if (app.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return Problem.NOT_ALLOWED;
        if (!a.isEnabled()) return Problem.OFF;
        if (Build.VERSION.SDK_INT >= 28 && Build.VERSION.SDK_INT < 31) {                           /* until Android 11 a search needs the location switch too */
            LocationManager l = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
            if (l != null && !l.isLocationEnabled()) return Problem.LOCATION_OFF;
        }
        return Problem.NONE;
    }

    /* ---------------------------------------------------------------- the start screen: one button, one line of text */
    private static void pressed() {
        Problem p = problem();
        boolean asked;
        synchronized (LOCK) { asked = search.asked(); }
        if (asked && p == Problem.NONE) { ask(false); return; }
        ask(true);
        Client f = front;
        if (f != null && (p == Problem.NOT_ALLOWED || p == Problem.OFF)) f.ask(p == Problem.OFF ? PadWire.ASK_BLUETOOTH : blocked ? PadWire.ASK_SETTINGS : PadWire.ASK_PERMISSION);
    }
    /** The user wants to connect one now (true), or no longer. */
    private static void ask(boolean on) {
        synchronized (LOCK) { search.ask(on); }
        if (on) askEnd = PadBle.now() + ASK_MS;
        notice = passing = "";
        Log.i(TAG, on ? "asked for: searching for anything with SYNC held" : "the search from the start screen ends");
    }
    private static void tell(long now) {
        int status = PadWire.IDLE, battery = -1;
        String text, on = null, coming = null, kind = PadProto.kindName(PadProto.GAMECUBE);
        boolean asked, none;
        synchronized (LOCK) {
            asked = search.asked(); none = book.pads.isEmpty();
            for (Ble b : ble) {
                if (b.io.link.isClosed()) continue;                 /* drop comes in a moment */
                if (!b.io.link.isReady() || b.pad == null) coming = b.io.link.stage();
                else if (on == null || b.io.link.player() == 0) { on = b.pad.name(); battery = b.charge.shown(); }
            }
        }
        Problem p = problem();
        if (coming != null) { status = PadWire.CONNECTING; text = kind + " found. " + coming + "…"; }
        else if (p != Problem.NONE) {
            status = asked || !none ? PadWire.PROBLEM : PadWire.IDLE;
            text = p == Problem.NO_BLUETOOTH ? "This device has no Bluetooth LE."
                    : p == Problem.OFF ? "Bluetooth is off. Press to switch it on."
                    : p == Problem.LOCATION_OFF ? "This Android version finds Bluetooth controllers only while Location is switched on."
                    : blocked ? name() + " may not use Bluetooth. Press to open Android's settings, and allow \"Nearby devices\" there."
                    : "Press to connect. Android then asks whether " + name() + " may use nearby devices: allow it.";
        }
        else if (asked) {
            status = PadWire.SEARCHING;
            text = !passing.isEmpty() && now - passingAt < PASSING_MS ? passing : !notice.isEmpty() ? notice
                    : "Searching. Hold SYNC on the controller until its lights run.";
            if (scan == null) {
                long wait;
                synchronized (LOCK) { wait = search.startIn(now); }
                if (scanRefusedAt != 0 && now - scanRefusedAt < 30000) text = "Android refused the search. It is tried again by itself; if this stays, switch Bluetooth off and on.";
                else if (wait > 1500) text = "Android allows no new search for " + (wait + 999) / 1000 + " s. It goes on by itself.";
            }
            else if (now - scanAt > DEAF_MS && heard == 0) text += " No Bluetooth signal at all was heard so far.";
        }
        else if (on != null) { status = PadWire.CONNECTED; text = on + " is connected. It stays connected until 5 minutes after you leave the app. Press to add another one."; }
        else if (!notice.isEmpty() && scan != null) text = notice;
        else if (!none && scan != null) text = "Hold SYNC on the controller until its lights run: it connects by itself. Press to add a new one.";
        else text = "Press to search, then hold SYNC on the controller until its lights run.";
        Client f = front;
        String t = status + text + battery;
        if (f == null || t.equals(told)) return;
        told = t;
        f.status(status, text, battery);
    }
    private static String name() { return String.valueOf(app.getApplicationInfo().loadLabel(app.getPackageManager())); }
    private static void say(String s) { Client f = front; if (f != null) f.say(s); }

    /* ---------------------------------------------------------------- the battery */
    /** On "pads", at every tick. */
    private static void charge(Ble b, long now) {
        PadLink l = b.io.link;
        if (!l.isReady() || b.pad == null) return;
        if (l.isPaused()) { b.charge.pause(); return; }
        int mv = l.state.millivolt;
        if (b.charge.look(mv, now)) lookAt = 0;
        Client f = front;
        int p = f != null && f.game ? b.charge.low() : -1;          /* a sign in the game; the start screen shows the number all the time */
        if (p >= 0) { say(b.pad.name() + PadCharge.words(p)); b.chargeNoted = 0; lookAt = 0; }
        /* the voltage too: the table was measured with another kind of controller, and this shows how well it fits */
        if (b.charge.shown() >= 0 && (b.chargeNoted == 0 || now - b.chargeNoted >= CHARGE_MS)) {
            b.chargeNoted = now;
            Log.i(TAG, b.pad.name() + ": battery " + mv + " mV, shown as " + b.charge.shown() + " %, power " + Integer.toHexString(l.state.power));
        }
    }

    /* ---------------------------------------------------------------- the book */
    private static File file() { return new File(app.getFilesDir(), "controllers.txt"); }
    private static PadBook read() {
        try { return PadBook.parse(new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8)); } catch (IOException e) { return new PadBook(); }
    }
    private static void save(String text) {
        File f = file(), n = new File(f.getPath() + ".new");
        try (FileOutputStream o = new FileOutputStream(n)) { o.write(text.getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { Log.w(TAG, "cannot be kept"); return; }
        if (!n.renameTo(f)) Log.w(TAG, "cannot be kept");
    }

    /* ---------------------------------------------------------------- reports: on the thread they come in on */
    static void push(int slot, PadLink l) {
        synchronized (l) {                                          /* not after its end: the gamepad may be somebody else's then */
            PadProto.State s = l.state;
            Client f = front;
            if (f != null && !l.isClosed()) f.state(slot, s);
        }
    }

    /* ---------------------------------------------------------------- the thread "pads" */
    private static List<Ble> all() { synchronized (LOCK) { return new ArrayList<>(ble); } }
        private static void tick(Handler me) {
                long now = PadBle.now(), away = awaySince;
        awayFor = away != 0 ? awayFor + Math.min(Math.max(now - tickAt, 0), 1000) : 0;      /* only what this process was awake for */
        tickAt = now;
        boolean fast = false;
        for (Ble b : all()) {
            PadLink l = b.io.link;
            long o = away != 0 ? 0 : b.out;                         /* away: nobody would say when the motor stops */
            l.want(o >>> 32 == 0 ? l.player() : (int) (o >>> 32) - 1, (int) (o & 0xffff), (int) (o >>> 16 & 0xffff));
            try {
                if (l.tick(now)) push(b.slot, l);
                if (l.pause(away != 0 && now - away > PAUSE_MS, now)) push(b.slot, l);
            } catch (RuntimeException e) { Log.w(TAG, "" + e); l.dropped("Android refused it (" + e.getClass().getSimpleName() + ")"); }      /* never the game with it */
            if (l.rate.window(now) && !l.isPaused()) Log.i(TAG, l.rate.perSecond + " reports/s, longest pause " + l.rate.longest + " ms, thrown away " + l.decoder.bad + " bad, " + l.decoder.late + " late");
            charge(b, now);
            fast |= !l.isPaused();
        }
        if (now - lookAt >= LOOK_MS) {
            lookAt = now;
            boolean over;
            synchronized (LOCK) { over = search.asked() && now > askEnd; }
            if (over) ask(false);
            if (awayFor > AWAY_MS && !all().isEmpty()) letGo("left " + AWAY_MS / 60000 + " minutes ago");
            look(now);
            if (scan != null && now - reportAt >= REPORT_MS) { reportAt = now; Log.i(TAG, "search: running for " + (now - scanAt) / 1000 + " s, " + heard + " adverts heard, " + ours + " of Nintendo's company"); }
            tell(now);
        }
        me.postDelayed(() -> tick(me), fast ? FAST_MS : SLOW_MS);
    }
    private static final PadLink.Listener EVENTS = new PadLink.Listener() {
        /* on the thread of the event, with the link's lock held: only noted here, done on "pads" */
        @Override public void ready(PadLink l) { if (running) pads.post(() -> came(l)); }
        @Override public void lost(PadLink l, String why) { if (running) pads.post(() -> drop(l, why)); }
        @Override public void note(PadLink l, String what) { Log.i(TAG, what); }
    };
    private static void came(PadLink l) {
        String text = null, name = null;
        synchronized (LOCK) {
            if (!running || l.isClosed()) return;
            for (Ble b : ble) if (b.io.link == l) {
                search.worked(b.io.address);
                if (b.pad == null) { b.pad = book.entry(b.io.address); text = book.text(); }
                name = b.pad.name();
                Client f = front;
                b.out = 0;
                if (f != null) f.open(b.slot, b.pad.number);
            }
        }
        if (name == null) return;
        notice = "";
        ask(false);
        cameAt = PadBle.now();
        lookAt = 0;
        say(name + " connected");
        if (text != null) save(text);
        if (awaySince != 0) arm(PadBle.now() + AWAY_MS);            /* it came while nobody is here */
    }
    /** why = null: we let go of it */
    private static void drop(PadLink l, String why) {
        synchronized (LOCK) {
            if (!running) return;
            for (int i = ble.size() - 1; i >= 0; i--) if (ble.get(i).io.link == l) {
                Ble b = ble.remove(i);
                Client f = front;
                if (f != null) f.close(b.slot);
                search.free(b.slot);
                search.lookFor(PadBle.now());
                if (why == null) continue;
                String name = b.pad != null ? b.pad.name() : PadProto.kindName(PadProto.GAMECUBE);
                if (l.played()) notice = name + " was lost. Hold SYNC on it to connect it again.";
                else {
                    search.failed(b.io.address, PadBle.now());      /* it never got as far as playing: tried again while SYNC is held */
                    notice = name + " could not be connected: " + why + ". Keep SYNC held, it is tried again.";
                }
                Log.i(TAG, name + ": " + why);
                if (l.played()) say(notice);
            }
        }
        lookAt = 0;
    }
    private static void letGo(String why) {
        Log.i(TAG, "the app was " + why + ": it lets its controllers go");
        for (Ble b : all()) { b.io.link.close(); drop(b.io.link, null); }
    }

    /* ---------------------------------------------------------------- away from the screen, and back */
    /** at = 0 takes it back. Not exact, so it needs no permission. */
    private static void arm(long at) {
        AlarmManager m = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (m == null) return;
        PendingIntent p = PendingIntent.getBroadcast(app, 0, new Intent(app, PadAlarm.class).addFlags(Intent.FLAG_RECEIVER_FOREGROUND), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        try { if (at == 0) m.cancel(p); else m.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, p); } catch (RuntimeException e) { Log.w(TAG, "alarm: " + e); }
    }
    static void alarm(Runnable done) {
        if (running) pads.post(PadHub::rung);
        new Handler(Looper.getMainLooper()).postDelayed(done, 1000);      /* until then Android keeps the app awake */
    }
    private static void rung() {
        long since = awaySince, now = PadBle.now();
        if (!running || since == 0 || all().isEmpty()) return;
        long left = AWAY_MS - (now - since);
        PowerManager m = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        boolean on = m == null || m.isInteractive(), sure = !on || second != 0 && now >= second - NEAR_MS && now <= second + LATE_MS;
        if (left > NEAR_MS) { second = 0; arm(now + left); return; }
        if (!sure) { second = now + SURE_MS; arm(second); return; }
        if (awaySince != 0) letGo("left " + (now - since) / 1000 + " s ago");
    }
    private static void watch(Handler h) {
        radio = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                int s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0);
                if (!running) return;
                if (s == BluetoothAdapter.STATE_ON) again();
                /* Android does not tell each connection that Bluetooth was switched off */
                else if (s == BluetoothAdapter.STATE_TURNING_OFF || s == BluetoothAdapter.STATE_OFF) { stopScan(); for (Ble b : all()) b.io.link.dropped("Bluetooth was switched off"); }
            }
        };
        IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);      /* only Android itself can send it; "not exported" can miss what its Bluetooth app sends */
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(radio, f, null, h, Context.RECEIVER_EXPORTED); else app.registerReceiver(radio, f, null, h);
    }
    /** After a permission was given, Bluetooth was switched on, or the user came back. */
    private static void again() { synchronized (LOCK) { search.lookFor(PadBle.now()); } adopted.clear(); adoptAt = lookAt = 0; }

    /* ---------------------------------------------------------------- looking for controllers */
    private static boolean busy() { for (Ble b : ble) if (!b.io.link.isReady()) return true; return false; }      /* LOCK held */
    /** Android's own controllers (an Xbox one, say): with two stick axes; not everything with arrow keys. */
    private static boolean othersPlay() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual() || (d.getSources() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) continue;
            if (d.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_JOYSTICK) != null && d.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_JOYSTICK) != null) return true;
        }
        return false;
    }
    private static void look(long now) {
        adopt(now);                                                 /* first: what is taken over is not searched for */
        PadSearch.Mode want;
        boolean open;
        int missing = 0, ready = 0;
        synchronized (LOCK) {
            for (Ble b : ble) if (b.io.link.isReady()) ready++;
            for (PadBook.Pad p : book.pads) { boolean on = false; for (Ble b : ble) on |= b.io.address.equalsIgnoreCase(p.address); if (!on) missing++; }
        }
        boolean others = missing > 0 && (ready > 0 || othersPlay());
        synchronized (LOCK) {
            want = awaySince != 0 ? PadSearch.Mode.NONE : search.mode(now, missing, busy(), others, !others);
            open = search.unfiltered();
        }
        if (scan != null && scanOpen && !deaf && now - scanAt > DEAF_MS && heard == 0) {
            deaf = true;                                            /* a device that gives a search without a filter nothing: with one, then */
            Log.w(TAG, "search: nothing at all heard in " + DEAF_MS / 1000 + " s without a filter: going on with Nintendo's company number as the filter");
        } else if (scan != null && !scanOpen && deaf && now - scanAt > 2 * DEAF_MS && heard == 0) deaf = false;      /* neither: in turns */
        open &= !deaf;
        if (scan != null && problem() == Problem.OFF) stopScan();   /* it is dead, and nobody told us */
        if (want == PadSearch.Mode.NONE) stopScan();
        else if (scan == null || want != scanMode || open != scanOpen || now - scanAt > PadSearch.RENEW_MS) startScan(want, open);
    }
    private static BluetoothManager bluetooth() { return (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE); }
    private static BluetoothLeScanner scanner() {
        BluetoothManager m = bluetooth();
        BluetoothAdapter a = m == null ? null : m.getAdapter();
        return a == null || !a.isEnabled() ? null : a.getBluetoothLeScanner();
    }
    /** A few letters that tell two controllers apart in the log and say nothing else: never the address itself. */
    private static String tag(String address) { return "#" + Integer.toHexString(0x1000 | (address.hashCode() * 0x9e3779b1) >>> 20); }
    /* one that runs goes on until Android would take another start */
    private static void startScan(PadSearch.Mode mode, boolean open) {
        BluetoothLeScanner s = problem() == Problem.NONE ? scanner() : null;
        long now = PadBle.now();
        synchronized (LOCK) { if (s == null || !search.mayStart(now)) return; }
        stopScan();
        ScanCallback c = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult r) {
                heard++;                                            /* Android calls this on one thread */
                ScanRecord a = r.getScanRecord();
                byte[] d = a == null ? null : a.getManufacturerSpecificData(PadProto.COMPANY);
                if (d == null) return;
                ours++;
                BluetoothDevice dev = r.getDevice();
                int rssi = r.getRssi();
                if (running) pads.post(() -> found(dev, d, rssi));
            }
            @Override public void onBatchScanResults(List<ScanResult> l) { for (ScanResult r : l) onScanResult(0, r); }
            @Override public void onScanFailed(int error) {
                /* 1 = it runs already, 2 = Android could not register the app, 6 = too many starts in 30 s */
                Log.w(TAG, "search failed: error " + error);
                scanRefusedAt = PadBle.now();
                if (running) pads.post(() -> { if (scan == this) scan = null; });
            }
        };
        /* With a filter: only the company number, the simplest thing a radio chip can match. The rest is decided here (found) */
        List<ScanFilter> f = open ? null : Collections.singletonList(new ScanFilter.Builder().setManufacturerData(PadProto.COMPANY, new byte[0]).build());
        int m = mode == PadSearch.Mode.FAST ? ScanSettings.SCAN_MODE_LOW_LATENCY : mode == PadSearch.Mode.NORMAL ? ScanSettings.SCAN_MODE_BALANCED : ScanSettings.SCAN_MODE_LOW_POWER;
        try {
            heard = ours = 0;
            s.startScan(f, new ScanSettings.Builder().setScanMode(m).setReportDelay(0).build(), c);
            scan = c; scanMode = mode; scanOpen = open; scanAt = reportAt = now;
            Log.i(TAG, "search start: " + mode + ", " + (open ? "no filter" : "filter: company 0x0553"));
        } catch (RuntimeException e) { Log.w(TAG, "no search: " + e); scanRefusedAt = now; }
    }
    private static void stopScan() {
        ScanCallback c = scan;
        scan = null;
        if (c == null) return;
        Log.i(TAG, "search stop: " + heard + " adverts heard, " + ours + " of Nintendo's company");
        try { BluetoothLeScanner s = scanner(); if (s != null) s.stopScan(c); } catch (RuntimeException ignored) { }
    }
    /** An advert of Nintendo's company number. Every one is judged; into the log goes each controller every 2 s, and whenever the verdict changes. */
    private static void found(BluetoothDevice d, byte[] data, int rssi) {
        if (!running || scan == null || awaySince != 0) return;
        int kind = PadProto.advertKind(data) == PadProto.GAMECUBE ? PadProto.GAMECUBE : PadProto.NONE;
        boolean sync = PadProto.advertSync(data);
        String address = d.getAddress(), why;
        long now = PadBle.now();
        PadBook.Pad known;
        synchronized (LOCK) {
            for (Ble o : ble) if (o.io.address.equalsIgnoreCase(address)) return;
            known = book.find(address);
            why = search.refusal(kind, sync, known != null);
            if (why == null && busy()) why = "another one is being connected";
            if (why == null && !search.mayTry(address, now)) why = "its last connection failed a moment ago: waiting";
        }
        if (kind != PadProto.NONE && !sync) { passing = PadProto.kindName(kind) + " is near, but calls its own console. Hold its SYNC button until the lights run."; passingAt = now; }
        String key = tag(address) + why;
        Long last = said.get(key);
        if (last == null || now - last >= 2000) {
            if (said.size() > 200) said.clear();
            said.put(key, now);
            Log.i(TAG, "advert " + tag(address) + ": product " + Integer.toHexString(PadProto.advertProduct(data)) + ", " + (sync ? "SYNC held" : "calls a console") + ", " + rssi + " dBm"
                    + (known != null ? ", remembered" : "") + ", " + PadProto.advertText(data) + " -> " + (why == null ? "connecting" : "not taken: " + why));
        }
        if (why == null) connect(d, known);
    }
    /** known = its entry in the book, null = new here */
    private static void connect(BluetoothDevice d, PadBook.Pad known) {
        Ble b = new Ble();
        synchronized (LOCK) {
            if (!running) return;
            if ((b.slot = search.open(d.getAddress())) < 0) { notice = "Eight controllers are connected already."; return; }
            b.pad = known;
            b.io = new PadBle(d, PadProto.GAMECUBE, b.slot, EVENTS);
            ble.add(b);
        }
        stopScan();                                                 /* a search and a new connection share the radio */
        notice = "";
        lookAt = 0;
        boolean ok = false;
        try { ok = b.io.connect(app, d); } catch (RuntimeException e) { Log.w(TAG, "no connection: " + e); }
        if (!ok) b.io.link.dropped("Android refused the connection");
    }
    /** At the start, and back on the screen: a controller of the book that another app has connected is taken as
     *  it is, without SYNC, as a second user of the same link. Each is tried once. */
    private static void adopt(long now) {
        if (awaySince != 0 || now - adoptAt < 1000) return;
        adoptAt = now;
        synchronized (LOCK) { if (book.pads.isEmpty() || !search.adopts(now)) return; }
        if (problem() != Problem.NONE) return;
        List<BluetoothDevice> on;
        try { on = bluetooth().getConnectedDevices(BluetoothProfile.GATT); } catch (RuntimeException e) { Log.w(TAG, "connected devices: " + e); return; }
        for (BluetoothDevice d : on) {
            String address = d.getAddress();
            PadBook.Pad p;
            synchronized (LOCK) {
                p = book.find(address);
                boolean have = false;
                for (Ble o : ble) have |= o.io.address.equalsIgnoreCase(address);
                if (p == null || have || !adopted.add(address.toUpperCase(Locale.ROOT))) continue;
            }
            Log.i(TAG, "taking over " + tag(address) + ": it is connected already, no SYNC needed");
            connect(d, p);
        }
    }
}
