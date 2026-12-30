/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The controllers that were connected here once: they may connect again without the settings screen. A small text, one line each. No Android types. */
final class PadBook {
    static final class Pad {
        final String address;
        final int number;                                           /* 1, 2, ..: it keeps it, and with it its place in the list */
        Pad(String address, int number) { this.address = address; this.number = number; }
        String name() { return PadProto.kindName(PadProto.GAMECUBE) + (number > 1 ? " " + number : ""); }
    }
    static final int MAX = 16;
    final List<Pad> pads = new ArrayList<>();

    /** A line it does not understand is left out. */
    static PadBook parse(String text) {
        PadBook b = new PadBook();
        if (text == null) return b;
        for (String line : text.split("\n")) {
            String[] w = line.trim().split("\\s+");
            if (w.length != 3 || !w[0].equals("pad") || !address(w[1]) || b.find(w[1]) != null || !w[2].matches("[0-9]{1,2}") || b.pads.size() >= MAX) continue;
            int n = Integer.parseInt(w[2]);
            if (n > 0 && n <= MAX && !b.taken(n)) b.pads.add(new Pad(w[1].toUpperCase(Locale.ROOT), n));
        }
        return b;
    }
    String text() {
        StringBuilder s = new StringBuilder();
        for (Pad p : pads) s.append("pad ").append(p.address).append(' ').append(p.number).append('\n');
        return s.toString();
    }
    static boolean address(String a) { return a != null && a.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}"); }
    Pad find(String address) { for (Pad p : pads) if (p.address.equalsIgnoreCase(address)) return p; return null; }
    private boolean taken(int number) { for (Pad p : pads) if (p.number == number) return true; return false; }
    /** The controller's entry, a new one if it has none. When the book is full, the oldest goes. */
    Pad entry(String address) {
        Pad p = find(address);
        if (p != null) return p;
        if (pads.size() >= MAX) pads.remove(0);
        int n = 1;
        while (taken(n)) n++;
        p = new Pad(address.toUpperCase(Locale.ROOT), n);
        pads.add(p);
        return p;
    }
}
