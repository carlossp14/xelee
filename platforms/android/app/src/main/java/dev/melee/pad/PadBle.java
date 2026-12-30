/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * A controller over Bluetooth LE: does for PadLink what Android's BluetoothGatt can do. Reports are read on the
 * thread Bluetooth calls on and go straight to the hub (PadHub.push).
 */
@SuppressLint("MissingPermission")                                  /* PadHub asked, and a SecurityException is caught there and here */
final class PadBle extends BluetoothGattCallback implements PadLink.Io {
    private static final UUID CCCD = UUID.fromString(PadProto.CCCD);
    private static final int WRITE_MS = 1000;
    final String address;
    final PadLink link;
    private final int slot;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic input, command, reply, rumble;
    private volatile long writing;                                  /* a write is under way since (0 = none): Android takes one at a time */
    private boolean closed;

    PadBle(BluetoothDevice d, int kind, int slot, PadLink.Listener l) {
        address = d.getAddress();
        this.slot = slot;
        link = new PadLink(kind, true, this, l, now());
    }
    static long now() { return SystemClock.elapsedRealtime(); }
    /** false: Android refuses */
    boolean connect(Context c, BluetoothDevice d) {
        /* direct, LE, the plain radio mode, no bond: exactly what joycon2android does with real units */
        link.note("connectGatt, bond state " + d.getBondState() + " (10 = none)");
        BluetoothGatt g = d.connectGatt(c, false, this, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK);
        synchronized (this) {
            if (closed) { if (g != null) g.close(); return false; }
            gatt = g;
        }
        return g != null;
    }
    private synchronized BluetoothGatt gatt() { return closed ? null : gatt; }

    /* ---------------------------------------------------------------- what PadLink asks for */
    @Override public boolean mtu(int bytes) { BluetoothGatt g = gatt(); return g != null && g.requestMtu(bytes); }
    @Override public boolean discover() { BluetoothGatt g = gatt(); return g != null && g.discoverServices(); }
    @Override public boolean can(String characteristic) {
        BluetoothGattCharacteristic c = PadProto.INPUT.equals(characteristic) ? input : reply;
        return c != null && c.getDescriptor(CCCD) != null;
    }
    @Override public boolean subscribe(String characteristic) {
        BluetoothGatt g = gatt();
        BluetoothGattCharacteristic c = PadProto.INPUT.equals(characteristic) ? input : reply;
        BluetoothGattDescriptor d = c == null ? null : c.getDescriptor(CCCD);
        if (g == null || d == null || busy() || !g.setCharacteristicNotification(c, true)) return false;
        if (Build.VERSION.SDK_INT >= 33) return g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS;
        return old(g, d);
    }
    @Override public boolean command(byte[] data) { return write(command, data); }
    @Override public boolean rumble(byte[] data, int length) { return write(rumble, length == data.length ? data : java.util.Arrays.copyOf(data, length)); }
    private boolean busy() { return writing != 0 && now() - writing < WRITE_MS; }
    private boolean write(BluetoothGattCharacteristic c, byte[] data) {
        BluetoothGatt g = gatt();
        if (g == null || c == null || busy()) return false;
        writing = now();                                            /* before the call: its answer can come at once, on another thread */
        boolean ok = Build.VERSION.SDK_INT >= 33 ? g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS : old(g, c, data);
        if (!ok) writing = 0;
        return ok;
    }
    @SuppressWarnings("deprecation") private static boolean old(BluetoothGatt g, BluetoothGattDescriptor d) { return d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) && g.writeDescriptor(d); }
    @SuppressWarnings("deprecation") private static boolean old(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] data) {
        c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
        return c.setValue(data) && g.writeCharacteristic(c);
    }
    @Override public void fast() {
        BluetoothGatt g = gatt();
        if (g == null) return;
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
        /* no other radio mode is asked for: no source that works with real units does, and nobody knows how they take it.
         * 7.5 ms between two reports instead of 15: a method of Android's that is not public; without it nothing is lost */
        try {
            Method m = BluetoothGatt.class.getMethod("requestLeConnectionUpdate", int.class, int.class, int.class, int.class, int.class, int.class);
            m.invoke(g, 6, 6, 0, 500, 0, 0);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }
    /* only on this side: Android then throws the reports away instead of sending them to the app. Nothing is written to the controller */
    @Override public void listen(boolean on) {
        BluetoothGatt g = gatt();
        if (g == null) return;
        try { if (input != null) g.setCharacteristicNotification(input, on); if (reply != null) g.setCharacteristicNotification(reply, on); } catch (RuntimeException ignored) { }
    }
    @Override public void close() {
        BluetoothGatt g;
        synchronized (this) { closed = true; g = gatt; gatt = null; }
        if (g == null) return;
        try { g.disconnect(); g.close(); } catch (RuntimeException ignored) { }      /* Bluetooth is being switched off */
    }

    /* ---------------------------------------------------------------- what Android tells */
    @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
        link.note("connection state " + state + " (2 = connected), status " + status);
        if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            synchronized (this) { if (closed) return; gatt = g; }
            link.connected(now());
        } else if (state != BluetoothProfile.STATE_CONNECTING) link.dropped(why(status));
    }
    /** Android's numbers in words, with what to do. */
    static String why(int status) {
        switch (status) {
            case 0x3e: return "it did not answer the call (status 62): SYNC was not held, or it gave up meanwhile";
            case 0x08: return "the radio lost it (status 8): too far away, or its battery is empty";
            case 0x13: return "it hung up (status 19)";
            case 0x16: return "the glasses hung up (status 22)";
            case 0x85: return "Android could not connect (status 133): hold SYNC again, or switch Bluetooth off and on";
            case 0x93: return "the call took too long (status 147)";
            default: return "Bluetooth status " + status;
        }
    }
    @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) { link.gotMtu(mtu, status == BluetoothGatt.GATT_SUCCESS, now()); }
    @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
        StringBuilder all = new StringBuilder();
        for (BluetoothGattService x : g.getServices()) all.append(' ').append(x.getUuid().toString(), 0, 8).append('/').append(x.getCharacteristics().size());
        link.note("services, status " + status + ":" + all + " (first 8 digits / number of channels)");
        BluetoothGattService s = g.getService(UUID.fromString(PadProto.SERVICE));
        int side = PadProto.NONE;
        for (int k = PadProto.GAMECUBE; s != null && k <= PadProto.JOYCON_R; k++) {
            BluetoothGattCharacteristic c = find(g, PadProto.rumbleUuid(k));
            if (c != null) { rumble = c; side = k; }
        }
        input = find(g, PadProto.INPUT); command = find(g, PadProto.COMMAND); reply = find(g, PadProto.REPLY);
        if (side == PadProto.NONE && s != null) side = link.kind();      /* no rumble channel seen: what its advert said */
        link.note("channels: input " + (input != null) + ", command " + (command != null) + ", answers " + (reply != null) + ", rumble " + (rumble != null) + ", kind " + side);
        link.gotServices(input == null || command == null ? PadProto.NONE : side, now());
    }
    private static BluetoothGattCharacteristic find(BluetoothGatt g, String uuid) {
        UUID u = UUID.fromString(uuid);
        for (BluetoothGattService s : g.getServices()) { BluetoothGattCharacteristic c = s.getCharacteristic(u); if (c != null) return c; }
        return null;
    }
    @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
        link.subscribed(d.getCharacteristic().getUuid().toString(), status == BluetoothGatt.GATT_SUCCESS, now());
    }
    @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { writing = 0; }
    @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] v) { got(c, v); }
    @SuppressWarnings("deprecation") @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) { if (Build.VERSION.SDK_INT < 33) got(c, c.getValue()); }
    private void got(BluetoothGattCharacteristic c, byte[] v) {
        if (v == null) return;
        if (c == input) { if (link.report(v, 0, v.length, now())) PadHub.push(slot, link); }
        else if (c == reply) link.reply(v, v.length, now());
    }
}
