/* SPDX-License-Identifier: GPL-3.0-or-later */
package dev.melee.pad;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

/** A short text as a small picture that floats before the player for a few seconds: in the headset's game no Android window shows. */
final class PadSign {
    private PadSign() {}
    private static final int WIDEST = 760, EDGE = 26, LINE = 3;
    private static final float SECONDS = 6;

    /** false: this process has no headset to show it in */
    static boolean show(String text) {
        try {
            TextPaint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            t.setTextSize(38); t.setColor(Color.WHITE); t.setTypeface(Typeface.DEFAULT_BOLD);
            int w = Math.min(WIDEST, (int) Math.ceil(Layout.getDesiredWidth(text, t)));
            StaticLayout l = StaticLayout.Builder.obtain(text, 0, text.length(), t, w).setAlignment(Layout.Alignment.ALIGN_CENTER).build();
            Bitmap b = Bitmap.createBitmap(w + 2 * EDGE, l.getHeight() + 2 * EDGE, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float in = LINE / 2f + 1, r = 22;
            p.setColor(Color.argb(225, 10, 12, 38));
            c.drawRoundRect(in, in, b.getWidth() - in, b.getHeight() - in, r, r, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(LINE); p.setColor(Color.rgb(184, 188, 203));
            c.drawRoundRect(in, in, b.getWidth() - in, b.getHeight() - in, r, r, p);
            c.translate(EDGE, EDGE);
            l.draw(c);
            int[] px = new int[b.getWidth() * b.getHeight()];
            b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());      /* not premultiplied, as aurora wants it */
            boolean shown = PadNative.sign(b.getWidth(), b.getHeight(), bytes(px), SECONDS);
            b.recycle();
            return shown;
        } catch (RuntimeException e) { android.util.Log.w("Pads", "no sign: " + e); return false; }
    }
    private static byte[] bytes(int[] px) {
        byte[] o = new byte[px.length * 4];
        for (int i = 0; i < px.length; i++) { int v = px[i]; o[4 * i] = (byte) (v >> 16); o[4 * i + 1] = (byte) (v >> 8); o[4 * i + 2] = (byte) v; o[4 * i + 3] = (byte) (v >>> 24); }
        return o;
    }
}
