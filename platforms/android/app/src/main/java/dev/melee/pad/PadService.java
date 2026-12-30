/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

/**
 * The process ":pads", which holds the connection to the controllers. The start screen and the game each have a process of their
 * own that ends with them (SDL can start once in a process), and a connection ends with the process that made it: so it is
 * neither's. Both are clients here (PadClient), and the controller stays while they come and go.
 *
 * PadHub belongs to the process, not to this service: Android ends a service nobody is bound to, and starts it again, as it likes.
 */
public final class PadService extends Service {
    private final Binder door = new Binder() {
        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
            if (code < PadWire.HERE || code > PadWire.ANSWER) return super.onTransact(code, in, out, flags);
            if (getCallingUid() != Process.myUid()) return false;   /* it is not exported either */
            try {
                IBinder who = in.readStrongBinder();
                if (who == null) return false;
                switch (code) {
                    case PadWire.HERE: PadHub.here(who, in.readInt()); break;
                    case PadWire.GONE: PadHub.gone(who); break;
                    case PadWire.PRESS: PadHub.press(who); break;
                    case PadWire.OUT: { int slot = in.readInt(); PadHub.out(who, slot, in.readLong()); break; }
                    default: { boolean ok = in.readInt() != 0; PadHub.answered(ok, in.readInt() != 0); break; }
                }
            } catch (RuntimeException e) { Log.w("Pads", "from a client: " + e); }
            return true;
        }
    };
    @Override public void onCreate() { super.onCreate(); PadHub.start(getApplicationContext()); }
    @Override public IBinder onBind(Intent i) { return door; }
    /** Started as well as bound: between the start screen's end and the game's start it is not at once the first process Android would end. */
    @Override public int onStartCommand(Intent i, int flags, int id) { return START_NOT_STICKY; }
}
