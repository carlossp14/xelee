/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.os.IBinder;

/** What PadClient and PadService say to each other. One way each, so neither ever waits for the other. */
final class PadWire {
    private PadWire() {}
    /* to the service; each starts with the client's own binder, which tells it who speaks */
    static final int HERE = IBinder.FIRST_CALL_TRANSACTION,         /* int: 0 = not on the screen, 1 = the start screen is, 2 = the game is */
            GONE = HERE + 1,                                        /* it ends */
            PRESS = HERE + 2,                                       /* the start screen's button */
            OUT = HERE + 3,                                         /* int slot, long: PadNative.out */
            ANSWER = HERE + 4;                                      /* what Android's question brought. int: 1 = allowed; int: 1 = it does not ask any more */
    /* to the client */
    static final int OPEN = HERE + 10,                              /* int slot, int number */
            CLOSE = HERE + 11,                                      /* int slot */
            STATE = HERE + 12,                                      /* int slot, int buttons, 6 x int axis */
            STATUS = HERE + 13,                                     /* int status, String, int battery */
            SAY = HERE + 14,                                        /* String: for a moment, wherever the player is */
            ASK = HERE + 15;                                        /* int: what only a window can ask Android for */
    static final int ASK_PERMISSION = 1, ASK_BLUETOOTH = 2, ASK_SETTINGS = 3;
    /* the start screen's words (melee: pads.h) */
    static final int IDLE = 0, SEARCHING = 1, CONNECTING = 2, CONNECTED = 3, PROBLEM = 4;
}
