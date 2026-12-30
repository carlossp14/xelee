/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The app has not been on the screen for a while (PadHub.arm). It wakes the process ":pads" when Android has frozen it. */
public final class PadAlarm extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) { PadHub.alarm(goAsync()::finish); }
}
