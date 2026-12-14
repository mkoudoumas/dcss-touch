package org.develz.crawl;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.widget.TextView;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

/*
 * Touch UI look (01-design-decisions section 23): one "dungeon" style for
 * every Android-drawn part (popups, button bars, text entry, the play
 * screen's bars and buttons), matching the game's own menus: dark stone
 * with thin bronze / gold borders and parchment-coloured text. Colour
 * means something: gold = the main choice, red = dangerous, dim = leave.
 *
 * Popup labels can ask for a kind with a first character (only labels
 * longer than one character, so the letter grid is never affected):
 *   '*' main choice (PRIMARY), '!' dangerous (DANGER).
 * '~' (rare, under More...) is handled by the popup itself.
 */
public final class DCSSTheme {

    private DCSSTheme() {}

    // backgrounds
    public static final int BAR = Color.parseColor("#12100d");
    public static final int PANEL = Color.parseColor("#17140f");
    public static final int PANEL_BORDER = Color.parseColor("#8b6d3f");
    public static final int DIM = Color.argb(170, 0, 0, 0);

    // text
    public static final int TEXT = Color.parseColor("#eee2c6");
    public static final int TEXT_DIM = Color.parseColor("#b3a891");
    public static final int TITLE = Color.parseColor("#e2c48a");

    // stat gauges: the usual green / yellow / red, in the game's tones
    public static final int HP_OK = Color.parseColor("#4f8a35");
    public static final int HP_WARN = Color.parseColor("#b88a2a");
    public static final int HP_DANGER = Color.parseColor("#a5322a");
    public static final int MP = Color.parseColor("#3c5ea6");
    public static final int XL = Color.parseColor("#a8842f");

    public enum Kind { NORMAL, PRIMARY, QUIET, DANGER }

    private static int fill(Kind k) {
        switch (k) {
            case PRIMARY: return Color.parseColor("#4f3c1a");
            case QUIET:   return Color.parseColor("#1f1c19");
            case DANGER:  return Color.parseColor("#461a17");
            default:      return Color.parseColor("#2b2621");
        }
    }

    private static int stroke(Kind k) {
        switch (k) {
            case PRIMARY: return Color.parseColor("#d0a95c");
            case QUIET:   return Color.parseColor("#3d3832");
            case DANGER:  return Color.parseColor("#b04a3f");
            default:      return Color.parseColor("#6a5636");
        }
    }

    public static int textColor(Kind k) {
        switch (k) {
            case PRIMARY: return Color.parseColor("#ffe7ad");
            case QUIET:   return TEXT_DIM;
            case DANGER:  return Color.parseColor("#ffd3cc");
            default:      return TEXT;
        }
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** A button background of the given kind. */
    public static GradientDrawable button(Context c, Kind k) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill(k));
        g.setCornerRadius(dp(c, 8));
        g.setStroke(Math.max(1, dp(c, 1)), stroke(k));
        return g;
    }

    /** A button while held down: lighter stone, bright gold edge. */
    public static GradientDrawable pressed(Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor("#40372d"));
        g.setCornerRadius(dp(c, 8));
        g.setStroke(Math.max(1, dp(c, 1.5f)), Color.parseColor("#d0a95c"));
        return g;
    }

    /** A button that shows itself pressed while held (clickable views). */
    public static Drawable stateful(Context c, Kind k) {
        return stateful(c, button(c, k));
    }

    public static Drawable stateful(Context c, Drawable normal) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_pressed }, pressed(c));
        s.addState(new int[] {}, normal);
        return s;
    }

    /** A button with its own meaning colour (Fire, Travel...), framed. */
    public static GradientDrawable coloured(Context c, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, 8));
        g.setStroke(Math.max(1, dp(c, 1)), Color.argb(110, 255, 230, 170));
        return g;
    }

    /** A popup / panel background: dark, with a gold frame. */
    public static GradientDrawable panel(Context c, boolean docked) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(PANEL);
        float r = dp(c, 12);
        if (docked)
            g.setCornerRadii(new float[] { r, r, r, r, 0, 0, 0, 0 });
        else
            g.setCornerRadius(r);
        g.setStroke(Math.max(1, dp(c, 1.5f)), PANEL_BORDER);
        return g;
    }

    /** A bar background along a screen edge, with a gold line on it. */
    public static Drawable bar(Context c, boolean lineOnTop) {
        LayerDrawable l = new LayerDrawable(new Drawable[] {
                new ColorDrawable(Color.parseColor("#5c4a2e")),
                new ColorDrawable(BAR) });
        int w = Math.max(1, dp(c, 1));
        l.setLayerInset(1, 0, lineOnTop ? w : 0, 0, lineOnTop ? 0 : w);
        return l;
    }

    // ---- font: Alegreya (SIL Open Font License, assets/fonts) ----
    // Static Bold / Medium cuts of the variable font (Android before 8
    // cannot choose a variable font's weight). Text Alegreya lacks (the
    // arrows, check marks...) falls back to the system font by itself.
    private static Typeface bold, medium;

    private static Typeface load(Context c, String file, Typeface fallback) {
        try {
            return Typeface.createFromAsset(c.getAssets(), "fonts/" + file);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public static Typeface bold(Context c) {
        if (bold == null)
            bold = load(c, "Alegreya-Bold.ttf", Typeface.DEFAULT_BOLD);
        return bold;
    }

    public static Typeface medium(Context c) {
        if (medium == null)
            medium = load(c, "Alegreya-Medium.ttf", Typeface.DEFAULT);
        return medium;
    }

    /** Alegreya on a text: bold for buttons, medium for titles / text.
     *  Modern numbers ("lnum"): its book-style ones make 10 look like 1o. */
    public static void font(TextView tv, boolean isBold) {
        tv.setTypeface(isBold ? bold(tv.getContext()) : medium(tv.getContext()));
        tv.setFontFeatureSettings("lnum");
    }

    /** The kind a label asks for with its first character. */
    public static Kind kindOf(String label) {
        if (label != null && label.length() > 1) {
            if (label.charAt(0) == '*')
                return Kind.PRIMARY;
            if (label.charAt(0) == '!')
                return Kind.DANGER;
        }
        return Kind.NORMAL;
    }

    /** The label without its kind character. */
    public static String stripKind(String label) {
        return kindOf(label) == Kind.NORMAL ? label : label.substring(1);
    }
}
