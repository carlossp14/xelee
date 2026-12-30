/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;

/**
 * One of the app's screens (the start screen, or the game: each has a process of its own) and its controllers: takes what the
 * process ":pads" sends (PadService) and gives it to the native side (PadNative), and the other way round. Its calls come on the
 * main thread; reports come on a Binder thread and go straight through.
 */
public final class PadClient implements ServiceConnection {
    private static final String TAG = "Pads";
    private static final int PERMISSION = 0x5AD0, TURN_ON = 0x5AD1, FAST_MS = 10, SLOW_MS = 100, HIDDEN_MS = 500;
    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper()), h;
    private final HandlerThread thread;
    private volatile IBinder service;
    private volatile boolean ended, seen, game;
    /* guarded by open: the gamepads there are, and what the service was told of each (-1 = nothing yet) */
    private final boolean[] open = new boolean[PadSearch.PADS];
    private final long[] told = new long[PadSearch.PADS];
    private boolean bound;
    private int presses;                                            /* thread "pads-out" */
    private boolean explained;                                      /* what Android said before it was asked, and when that was */
    private long permissionAt;

    private final Binder ear = new Binder() {
        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
            if (code < PadWire.OPEN || code > PadWire.ASK) return super.onTransact(code, in, out, flags);
            if (getCallingUid() != Process.myUid()) return false;
            try { heard(code, in); } catch (RuntimeException e) { Log.w(TAG, "from the service: " + e); }
            return true;
        }
    };

    private PadClient(Activity a, boolean game, int presses) {
        activity = a; this.game = game; this.presses = presses;
        thread = new HandlerThread("pads-out", Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        h = new Handler(thread.getLooper());
        bind();
        h.post(this::look);
    }
    /** In onCreate, after the native library is loaded. null: this build has no native side for it. */
    public static PadClient start(Activity a, boolean game) {
        try { return new PadClient(a, game, PadNative.presses()); } catch (UnsatisfiedLinkError e) { Log.w(TAG, "" + e); return null; }
    }
    /** onStart and onStop */
    public void seen(boolean on) {
        seen = on;
        if (on) try { activity.startService(new Intent(activity, PadService.class)); } catch (RuntimeException e) { Log.w(TAG, "not started, only bound: " + e); }
        here();
    }
    /** The start screen has given way to the game, in this same process: the build without a headset. */
    public void game(boolean on) { if (game != on) { game = on; here(); } }
    /** onDestroy */
    public void end() {
        if (ended) return;
        ended = true;
        send(PadWire.GONE, null);
        if (bound) { bound = false; try { activity.unbindService(this); } catch (RuntimeException ignored) { } }
        service = null;
        closeAll();
        thread.quitSafely();
    }

    /* ---------------------------------------------------------------- the service */
    private void bind() {
        bound = true;                                               /* also after a refusal Android wants its unbind */
        try {
            if (!activity.bindService(new Intent(activity, PadService.class), this, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) Log.w(TAG, "the service cannot be bound");
        } catch (RuntimeException e) { bound = false; Log.w(TAG, "the service: " + e); }
    }
    @Override public void onServiceConnected(ComponentName n, IBinder b) { if (ended) return; service = b; here(); }
    /** Its process is gone, and every connection with it. Android starts it again by itself. */
    @Override public void onServiceDisconnected(ComponentName n) { service = null; closeAll(); unknown(); }
    @Override public void onBindingDied(ComponentName n) {
        service = null;
        closeAll();
        unknown();
        if (ended) return;
        try { activity.unbindService(this); } catch (RuntimeException ignored) { }
        bind();
    }
    /** Nothing is connected, and nobody says anything about it for now. */
    private static void unknown() { PadNative.status(PadWire.IDLE, new byte[0], -1); }
    private void here() { Parcel p = Parcel.obtain(); p.writeInt(!seen ? 0 : game ? 2 : 1); send(PadWire.HERE, p); }
    /** p: what follows this client's own binder, null = nothing. It is recycled. false: nobody heard it */
    private boolean send(int code, Parcel p) {
        IBinder s = service;
        Parcel all = Parcel.obtain();
        try {
            if (s == null) return false;
            all.writeStrongBinder(ear);
            if (p != null) all.appendFrom(p, 0, p.dataSize());
            return s.transact(code, all, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException e) { return false; } finally { all.recycle(); if (p != null) p.recycle(); }
    }
    private void closeAll() { synchronized (open) { for (int i = 0; i < open.length; i++) if (open[i]) { open[i] = false; PadNative.close(i); } } }

    /** On a Binder thread, one after the other. On the path of a report nothing is allocated. */
    private void heard(int code, Parcel in) {
        if (ended) return;
        switch (code) {
            case PadWire.STATE: synchronized (open) { if (!ended) PadNative.state(in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt()); } break;
            case PadWire.OPEN: {
                int slot = in.readInt(), number = in.readInt();
                if (slot < 0 || slot >= open.length) return;
                synchronized (open) { if (ended) return; open[slot] = true; told[slot] = -1; PadNative.open(slot, number); }
                h.post(this::poll);
                break;
            }
            case PadWire.CLOSE: {
                int slot = in.readInt();
                if (slot < 0 || slot >= open.length) return;
                synchronized (open) { if (ended) return; open[slot] = false; PadNative.close(slot); }
                break;
            }
            case PadWire.STATUS: { int status = in.readInt(); String text = in.readString(); PadNative.status(status, String.valueOf(text).getBytes(StandardCharsets.UTF_8), in.readInt()); break; }
            case PadWire.SAY: { String text = in.readString(); main.post(() -> say(text)); break; }
            case PadWire.ASK: { int what = in.readInt(); main.post(() -> ask(what)); break; }
            default: break;
        }
    }

    /* ---------------------------------------------------------------- the thread "pads-out": what the game wants */
    private void look() {
        if (ended) return;
        boolean fast = poll();
        h.postDelayed(this::look, !seen ? HIDDEN_MS : fast ? FAST_MS : SLOW_MS);
    }
    /** true: there are controllers */
    private boolean poll() {
        boolean any = false;
        for (int i = 0; i < open.length; i++) {
            long o;
            synchronized (open) {
                if (!open[i]) continue;
                any = true;
                o = PadNative.out(i);
                if (o == told[i]) continue;
                told[i] = o;
            }
            Parcel p = Parcel.obtain();
            p.writeInt(i); p.writeLong(o);
            if (!send(PadWire.OUT, p)) synchronized (open) { told[i] = -1; }
        }
        int n = PadNative.presses();
        if (n != presses && send(PadWire.PRESS, null)) presses = n;      /* until the service is there the press waits */
        return any;
    }

    /* ---------------------------------------------------------------- the main thread: what only a window can do */
    private void say(String text) {
        if (ended || !seen || text == null) return;
        if (game && PadSign.show(text)) return;
        try { Toast.makeText(activity, text, Toast.LENGTH_LONG).show(); } catch (RuntimeException e) { Log.w(TAG, "" + e); }
    }
    private void ask(int what) {
        if (ended || !seen) return;
        try {
            if (what == PadWire.ASK_BLUETOOTH) activity.startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), TURN_ON);
            else if (what == PadWire.ASK_SETTINGS) activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.getPackageName(), null)));
            else if (what == PadWire.ASK_PERMISSION) {
                explained = activity.shouldShowRequestPermissionRationale(permissions()[0]);
                permissionAt = SystemClock.elapsedRealtime();
                activity.requestPermissions(permissions(), PERMISSION);
            }
        } catch (RuntimeException e) { Log.w(TAG, "cannot ask: " + e); }
    }
    /** onRequestPermissionsResult. false: this answer is not about the controllers */
    public boolean permissionResult(int request, int[] results) {
        if (request != PERMISSION) return false;
        boolean ok = results.length > 0;                            /* none: the question was cut short */
        for (int r : results) ok &= r == PackageManager.PERMISSION_GRANTED;
        /* "Not again" is known only from two things: Android would have explained it before and would not now, or it did not
         * show its question at all. A question that was swiped away looks like a first refusal otherwise */
        boolean notAgain = !ok && results.length > 0 && !activity.shouldShowRequestPermissionRationale(permissions()[0]) && (explained || SystemClock.elapsedRealtime() - permissionAt < 500);
        Parcel p = Parcel.obtain();
        p.writeInt(ok ? 1 : 0); p.writeInt(notAgain ? 1 : 0);
        send(PadWire.ANSWER, p);
        return true;
    }
    static String[] permissions() {
        return Build.VERSION.SDK_INT >= 31 ? new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT} : new String[] {Manifest.permission.ACCESS_FINE_LOCATION};
    }
}
