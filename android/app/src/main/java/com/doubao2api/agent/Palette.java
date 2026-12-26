package com.doubao2api.agent;

import android.content.Context;
import android.content.res.Configuration;

/** 取自 Workbuddy Agent 的明暗两套色板。 */
public final class Palette {
    public final boolean dark;
    public final int bg, surface, surface2, raise, line, lineSoft;
    public final int ink, ink2, ink3;
    public final int accent, accentSoft;
    public final int ok, okSoft, warn, warnSoft, bad, badSoft;

    private Palette(boolean dark) {
        this.dark = dark;
        if (dark) {
            bg = 0xFF0C0E14;
            surface = 0xFF14171F;
            surface2 = 0xFF1A1E28;
            raise = 0xFF202531;
            line = 0xFF262C3A;
            lineSoft = 0xFF1E232E;
            ink = 0xFFE8EBF2;
            ink2 = 0xFFA8B0C2;
            ink3 = 0xFF6B7488;
            accent = 0xFF5B7CFA;
            accentSoft = 0x215B7CFA;
            ok = 0xFF3DDC97;
            okSoft = 0x1F3DDC97;
            warn = 0xFFF5B544;
            warnSoft = 0x1FF5B544;
            bad = 0xFFF0655F;
            badSoft = 0x1FF0655F;
        } else {
            bg = 0xFFF4F5F8;
            surface = 0xFFFFFFFF;
            surface2 = 0xFFF8F9FB;
            raise = 0xFFFFFFFF;
            line = 0xFFE2E5EC;
            lineSoft = 0xFFECEEF3;
            ink = 0xFF0C0E14;
            ink2 = 0xFF545C6E;
            ink3 = 0xFF8B93A5;
            accent = 0xFF3D5FE0;
            accentSoft = 0x173D5FE0;
            ok = 0xFF0F9D63;
            okSoft = 0x1A0F9D63;
            warn = 0xFFB47611;
            warnSoft = 0x1CB47611;
            bad = 0xFFCF3B34;
            badSoft = 0x17CF3B34;
        }
    }

    public static Palette of(Context ctx) {
        String mode = "system";
        try {
            mode = ctx.getSharedPreferences("doubao_agent", Context.MODE_PRIVATE)
                    .getString("theme_mode", "system");
        } catch (Exception ignored) {
        }
        boolean darkMode;
        if ("dark".equals(mode)) darkMode = true;
        else if ("light".equals(mode)) darkMode = false;
        else darkMode = (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return new Palette(darkMode);
    }
}
