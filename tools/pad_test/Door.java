/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.app.Activity;
import android.content.*;
import java.util.function.Function;

/** HubTest's hand in one played process (it has the classes of this package for itself). */
public final class Door implements Function<Object[], Object> {
    private PadClient c;
    @Override public Object apply(Object[] a) {
        switch ((String) a[0]) {
            case "start": c = PadClient.start((Activity) a[1], (Boolean) a[2]); return null;
            case "seen": c.seen((Boolean) a[1]); return null;
            case "game": c.game((Boolean) a[1]); return null;
            case "end": c.end(); return null;
            case "answer": return c.permissionResult((Integer) a[1], (int[]) a[2]);
            case "press": PadNative.pressed++; return null;
            case "want": synchronized (PadNative.class) { PadNative.wants[(Integer) a[1]] = (Long) a[2]; } return null;
            case "open": return PadNative.open();
            case "number": return PadNative.number[(Integer) a[1]];
            case "buttons": return PadNative.buttons[(Integer) a[1]];
            case "reports": return PadNative.reports[(Integer) a[1]];
            case "status": return PadNative.status;
            case "text": return PadNative.text;
            case "battery": return PadNative.battery;
            case "sign": return PadNative.sign;
            case "service": return new PadService();
            case "alarm": new PadAlarm().onReceive((Context) a[1], (Intent) a[2]); return null;
            default: throw new Error("" + a[0]);
        }
    }
}
