package com.example.p2pmsg.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.TextView;

public final class UiUtil {
    private static final int[] PALETTE = {
            0xFF7C5CFF, 0xFF00B8A9, 0xFFF6416C, 0xFFFFB400, 0xFF3EA6FF, 0xFF2EC27E, 0xFFE86AF0
    };

    private UiUtil() {}

    public static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** Круглая аватарка с первой буквой имени, цвет зависит от имени. */
    public static void avatar(TextView v, String name) {
        String n = name == null ? "" : name.trim();
        String letter = n.isEmpty() ? "?" : n.substring(0, n.offsetByCodePoints(0, 1)).toUpperCase();
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(PALETTE[Math.abs(n.hashCode() % PALETTE.length)]);
        v.setBackground(g);
        v.setText(letter);
        v.setTextColor(Color.WHITE);
        v.setGravity(Gravity.CENTER);
        v.setTypeface(Typeface.DEFAULT_BOLD);
    }
}
