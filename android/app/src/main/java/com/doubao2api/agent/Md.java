package com.doubao2api.agent;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

/** 轻量 Markdown 渲染：代码块 / 行内代码 / 粗体。 */
public final class Md {
    private Md() {}

    public static boolean hasCode(String s) {
        return s != null && s.contains("```");
    }

    public static String firstCodeBlock(String s) {
        if (s == null) return "";
        int i = s.indexOf("```");
        if (i < 0) return "";
        int nl = s.indexOf('\n', i + 3);
        if (nl < 0) return "";
        int end = s.indexOf("```", nl + 1);
        if (end < 0) return "";
        return s.substring(nl + 1, end).trim();
    }

    public static CharSequence render(String src, int codeBg) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        if (src == null) return out;
        String[] parts = src.split("```", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (i % 2 == 1) {
                String code = part;
                int nl = part.indexOf('\n');
                if (nl >= 0) {
                    String first = part.substring(0, nl).trim();
                    if (!first.isEmpty() && first.length() <= 14 && !first.contains(" ")) {
                        code = part.substring(nl + 1);
                    }
                }
                int start = out.length();
                out.append(code.trim());
                int end = out.length();
                if (end > start) {
                    out.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(codeBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                if (i < parts.length - 1) out.append("\n");
            } else {
                appendInline(out, part, codeBg);
            }
        }
        return out;
    }

    private static void appendInline(SpannableStringBuilder out, String text, int codeBg) {
        int i = 0;
        while (i < text.length()) {
            int b = text.indexOf("**", i);
            int c = text.indexOf('`', i);
            if (b < 0 && c < 0) {
                out.append(text.substring(i));
                break;
            }
            if (b >= 0 && (c < 0 || b < c)) {
                int end = text.indexOf("**", b + 2);
                if (end < 0) {
                    out.append(text.substring(i));
                    break;
                }
                out.append(text.substring(i, b));
                int s = out.length();
                out.append(text.substring(b + 2, end));
                if (out.length() > s) {
                    out.setSpan(new StyleSpan(Typeface.BOLD), s, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                i = end + 2;
            } else {
                int end = text.indexOf('`', c + 1);
                if (end < 0) {
                    out.append(text.substring(i));
                    break;
                }
                out.append(text.substring(i, c));
                int s = out.length();
                out.append(text.substring(c + 1, end));
                if (out.length() > s) {
                    out.setSpan(new TypefaceSpan("monospace"), s, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(codeBg), s, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                i = end + 1;
            }
        }
    }
}
