package org.develz.crawl;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The stats panel that drops down under the top bar (01-design-decisions
 * section 31): "you" boxes (Will, Stealth, Speed, regeneration, time),
 * resistances as pips, every equipment slot with its item picture, the
 * god with piety stars and powers, noise, and status effects. Tapping a
 * thing explains it in a sheet over the panel; equipment and the god open
 * the game's own screens. The data comes from the game (output.cc
 * touch_push_panel): records split by \u001e, fields by \u001f.
 */
public class DCSSStatsPanel extends LinearLayout {

    public interface Listener {
        /** Close the panel. */
        void closePanel();
        /** Ask the game for something (main.cc _touch_map kinds 8 / 9). */
        void mapTouch(int kind, int x, int y);
    }

    private static final int GREEN = Color.parseColor("#8fae5a");
    private static final int RED = Color.parseColor("#e07060");
    private static final int PURPLE = Color.parseColor("#a070c0");
    private static final int PIP_OFF = Color.parseColor("#8a7f6c");
    // DCSS colour numbers 0-15 (status effect colours)
    private static final int[] DCSS_COLOURS = {
        Color.parseColor("#000000"), Color.parseColor("#3c5adc"),
        Color.parseColor("#3cb43c"), Color.parseColor("#2aa8a8"),
        Color.parseColor("#c83232"), Color.parseColor("#a040c0"),
        Color.parseColor("#b07030"), Color.parseColor("#bbbbbb"),
        Color.parseColor("#777777"), Color.parseColor("#6f8cff"),
        Color.parseColor("#6ee06e"), Color.parseColor("#5ee6e6"),
        Color.parseColor("#ff6060"), Color.parseColor("#e070ff"),
        Color.parseColor("#ffe050"), Color.parseColor("#ffffff"),
    };

    private final Listener listener;
    private final LinearLayout content;
    private final FrameLayout sheet;
    private final TextView sheetTitle, sheetBody;
    private final LinearLayout sheetList; // quick equip choices
    private String data = "";
    private boolean dirty = true;

    public DCSSStatsPanel(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setOrientation(VERTICAL);
        setBackground(DCSSTheme.bar(context, false));
        setClickable(true); // touches stop here

        // the content scrolls when it is taller than the screen (Huge text)
        final int closeH = dp(40);
        ScrollView scroll = new ScrollView(context) {
            @Override
            protected void onMeasure(int w, int h) {
                if (MeasureSpec.getMode(h) == MeasureSpec.AT_MOST)
                    h = MeasureSpec.makeMeasureSpec(
                            Math.max(0, MeasureSpec.getSize(h) - closeH),
                            MeasureSpec.AT_MOST);
                super.onMeasure(w, h);
            }
        };
        scroll.setFillViewport(false);
        content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        content.setPadding(dp(8), dp(6), dp(8), dp(6));
        scroll.addView(content);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT,
                                         LayoutParams.WRAP_CONTENT));

        TextView close = text("▲  Close", 14, DCSSTheme.TEXT_DIM, true);
        close.setGravity(Gravity.CENTER);
        close.setBackground(DCSSTheme.stateful(context,
                DCSSTheme.coloured(context, Color.parseColor("#211d18"))));
        close.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            listener.closePanel();
        });
        addView(close, new LayoutParams(LayoutParams.MATCH_PARENT, closeH));

        // ---- the description sheet (added over the panel by the play screen)
        sheet = new FrameLayout(context);
        sheet.setBackgroundColor(DCSSTheme.DIM);
        sheet.setClickable(true);
        sheet.setOnClickListener(v -> hideSheet());
        sheet.setVisibility(View.GONE);
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(VERTICAL);
        card.setBackground(DCSSTheme.panel(context, true));
        card.setPadding(dp(18), dp(16), dp(18), dp(14));
        card.setClickable(true);
        sheetTitle = text("", 20, DCSSTheme.TITLE, true);
        card.addView(sheetTitle);
        ScrollView bodyScroll = new ScrollView(context) {
            @Override
            protected void onMeasure(int w, int h) {
                int max = getResources().getDisplayMetrics().heightPixels / 2;
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
            }
        };
        sheetBody = text("", 16, DCSSTheme.TEXT, false);
        sheetBody.setLineSpacing(0, 1.15f);
        sheetBody.setPadding(0, dp(8), 0, dp(12));
        LinearLayout bodyBox = new LinearLayout(context);
        bodyBox.setOrientation(VERTICAL);
        bodyBox.addView(sheetBody);
        sheetList = new LinearLayout(context);
        sheetList.setOrientation(VERTICAL);
        sheetList.setPadding(0, 0, 0, dp(10));
        bodyBox.addView(sheetList);
        bodyScroll.addView(bodyBox);
        card.addView(bodyScroll, new LayoutParams(LayoutParams.MATCH_PARENT,
                                                  LayoutParams.WRAP_CONTENT));
        TextView sheetClose = text("Close", 17, DCSSTheme.TEXT, true);
        sheetClose.setGravity(Gravity.CENTER);
        sheetClose.setBackground(DCSSTheme.stateful(context, DCSSTheme.Kind.NORMAL));
        sheetClose.setOnClickListener(v -> hideSheet());
        card.addView(sheetClose, new LayoutParams(LayoutParams.MATCH_PARENT, dp(50)));
        sheet.addView(card, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
    }

    /** The sheet view; the play screen adds it above the panel. */
    public View sheetView() {
        return sheet;
    }

    /** Back button: closes the sheet first. */
    public boolean hideSheet() {
        if (sheet.getVisibility() != View.VISIBLE)
            return false;
        sheet.setVisibility(View.GONE);
        return true;
    }

    private void showSheet(String title, String body) {
        sheetTitle.setText(stars(title));
        sheetList.removeAllViews();
        sheetBody.setVisibility(View.VISIBLE);
        sheetBody.setText(body.trim().replaceAll("\n[ \t]*\n(\\s*\n)+", "\n\n"));
        sheet.setVisibility(View.VISIBLE);
    }

    /** Quick equip: the items that fit an empty slot; tap one = equip it
     *  (main.cc kind 10, takes a turn), so the panel closes. */
    private void showEquipChoices(String slot, String candidates, boolean quiver) {
        showSheet(quiver ? "Quiver: pick what to fire" : slot + ": put on", "");
        sheetBody.setVisibility(View.GONE);
        for (String c : candidates.split("\u001c")) {
            String[] f = c.split("\u001d", -1);
            if (f.length < 3)
                continue;
            final int inv = num(f[0]);
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(4), dp(10), dp(4));
            row.setBackground(DCSSTheme.stateful(getContext(), DCSSTheme.Kind.NORMAL));
            Bitmap bmp = tile(f[2]);
            if (bmp != null) {
                ImageView iv = new ImageView(getContext());
                BitmapDrawable d = new BitmapDrawable(getResources(), bmp);
                d.setFilterBitmap(false);
                iv.setImageDrawable(d);
                LayoutParams ilp = new LayoutParams(dp(36), dp(36));
                ilp.setMargins(0, 0, dp(10), 0);
                row.addView(iv, ilp);
            }
            TextView name = text(f[1], 16, DCSSTheme.TEXT, false);
            row.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            tap(row, () -> {
                hideSheet();
                listener.closePanel();
                listener.mapTouch(10, inv, quiver ? 1 : 0);
            });
            LayoutParams rlp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(54));
            rlp.setMargins(0, dp(3), 0, dp(3));
            sheetList.addView(row, rlp);
        }
    }

    /** New data from the game; built now if the panel shows, else on open. */
    public void setData(String d) {
        if (d == null || d.equals(data))
            return;
        data = d;
        dirty = true;
        if (getVisibility() == View.VISIBLE)
            rebuild();
    }

    /** Call when the panel opens. */
    public void onOpen() {
        if (dirty)
            rebuild();
    }

    // ---- building ----

    private void rebuild() {
        dirty = false;
        content.removeAllViews();
        List<String[]> you = new ArrayList<>(), res = new ArrayList<>(),
                eq = new ArrayList<>(), powers = new ArrayList<>(),
                status = new ArrayList<>();
        String[] god = null;
        int noise = 0;
        for (String rec : data.split("\u001e")) {
            String[] f = rec.split("\u001f", -1);
            if (f.length == 0)
                continue;
            switch (f[0]) {
                case "Y": if (f.length >= 5) you.add(f); break;
                case "R": if (f.length >= 7) res.add(f); break;
                case "E": if (f.length >= 6) eq.add(f); break;
                case "G": if (f.length >= 6) god = f; break;
                case "P": if (f.length >= 6) powers.add(f); break;
                case "N": if (f.length >= 2) noise = num(f[1]); break;
                case "S": if (f.length >= 4) status.add(f); break;
            }
        }

        // "you" boxes, 3 a row
        List<View> cells = new ArrayList<>();
        for (String[] f : you)
            cells.add(youBox(f));
        grid(cells, 3, dp(44));

        header("RESISTANCES");
        cells = new ArrayList<>();
        for (String[] f : res)
            cells.add(resistBox(f));
        grid(cells, 4, dp(34));

        header("EQUIPMENT");
        cells = new ArrayList<>();
        for (String[] f : eq)
            cells.add(equipBox(f));
        grid(cells, 4, LayoutParams.WRAP_CONTENT);

        if (god != null)
            godBox(god, powers);

        noiseRow(noise);

        header("STATUS EFFECTS · tap to read");
        if (status.isEmpty()) {
            TextView none = text("No status effects", 14, DCSSTheme.TEXT_DIM, false);
            none.setPadding(dp(2), dp(2), 0, dp(4));
            content.addView(none);
        } else {
            chips(status);
        }
    }

    private void header(String s) {
        TextView h = text(s, 12, DCSSTheme.TITLE, true);
        h.setLetterSpacing(0.06f);
        h.setPadding(dp(2), dp(8), 0, dp(3));
        content.addView(h);
    }

    /** Rows of `cols` cells; a short last row stretches to fill. */
    private void grid(List<View> cells, int cols, int height) {
        for (int i = 0; i < cells.size(); i += cols) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            int n = Math.min(cols, cells.size() - i);
            for (int k = 0; k < n; k++) {
                LayoutParams lp = new LayoutParams(0,
                        height == LayoutParams.WRAP_CONTENT ? LayoutParams.MATCH_PARENT : height, 1f);
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                row.addView(cells.get(i + k), lp);
            }
            content.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT,
                    height == LayoutParams.WRAP_CONTENT ? LayoutParams.WRAP_CONTENT
                                                        : height + dp(4)));
        }
    }

    private LinearLayout box(boolean vertical) {
        LinearLayout b = new LinearLayout(getContext());
        b.setOrientation(vertical ? VERTICAL : HORIZONTAL);
        b.setBackground(DCSSTheme.stateful(getContext(), DCSSTheme.Kind.NORMAL));
        return b;
    }

    private void tap(View v, Runnable r) {
        v.setOnClickListener(x -> {
            x.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            r.run();
        });
    }

    private View youBox(String[] f) {
        LinearLayout b = box(true);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(8), 0, dp(4), 0);
        b.addView(text(f[1], 12, DCSSTheme.TEXT_DIM, false));
        TextView v = text("", 15, DCSSTheme.TEXT, true);
        v.setText(pipColours(f[2]));
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        b.addView(v);
        b.setContentDescription(f[3]);
        tap(b, () -> showSheet(f[3], f[4]));
        return b;
    }

    private View resistBox(String[] f) {
        LinearLayout b = box(false);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(7), 0, dp(6), 0);
        TextView l = text(f[1], 13, DCSSTheme.TEXT, true);
        b.addView(l, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        int level = num(f[2]), max = num(f[3]);
        boolean immune = "1".equals(f[4]);
        SpannableStringBuilder p = new SpannableStringBuilder();
        if (immune)
            add(p, "∞", DCSSTheme.TITLE);
        else if (level < 0)
            add(p, repeat("−", -level), RED);
        else {
            add(p, repeat("+", level), DCSSTheme.TITLE);
            add(p, repeat("·", Math.max(0, max - level)), PIP_OFF);
        }
        TextView pips = text("", 17, DCSSTheme.TEXT, true);
        pips.setLetterSpacing(0.12f);
        pips.setText(p);
        b.addView(pips);
        b.setContentDescription(f[5]);
        tap(b, () -> showSheet(f[5], f[6]));
        return b;
    }

    private View equipBox(String[] f) {
        // E slot tile name inv dim [candidates]
        final String cands = f.length > 6 ? f[6] : "";
        final boolean canEquip = !cands.isEmpty();
        LinearLayout b = box(true);
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.setPadding(dp(3), dp(4), dp(3), dp(5));
        b.addView(text(f[1], 11, DCSSTheme.TEXT_DIM, false));
        View pic;
        Bitmap bmp = tile(f[2]);
        if (bmp != null) {
            ImageView iv = new ImageView(getContext());
            BitmapDrawable d = new BitmapDrawable(getResources(), bmp);
            d.setFilterBitmap(false);
            iv.setImageDrawable(d);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            pic = iv;
        } else {
            TextView ph = text(canEquip ? "+" : "", 20, DCSSTheme.TITLE, true);
            ph.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(4));
            g.setStroke(dp(1), canEquip ? DCSSTheme.PANEL_BORDER
                                        : Color.parseColor("#5a4c36"), dp(3), dp(2));
            ph.setBackground(g);
            pic = ph;
        }
        LayoutParams plp = new LayoutParams(dp(34), dp(34));
        plp.setMargins(0, dp(2), 0, dp(2));
        b.addView(pic, plp);
        TextView name = text(f[3], 12, DCSSTheme.TEXT, false);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setLineSpacing(0, 0.9f);
        b.addView(name, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        if ("1".equals(f[5]) && !canEquip)
            b.setAlpha(0.6f);
        final int inv = num(f[4]);
        b.setContentDescription(f[1] + ": " + f[3]);
        tap(b, () -> {
            if (inv >= 0) {
                listener.closePanel();
                listener.mapTouch(8, inv, 0);
            } else if (canEquip)
                showEquipChoices(f[1], cands, f[1].equals("Quiver"));
            else if (!f[3].equals("empty") && !f[3].equals("nothing"))
                showSheet(f[1] + ": " + f[3], emptySlotText(f[1], f[3]));
            // empty with nothing to put on: nothing happens
        });
        return b;
    }

    private static String emptySlotText(String slot, String name) {
        if (slot.equals("Quiver"))
            return "Nothing ready to fire. Hold the Fire button to choose what"
                 + " to fire or throw.";
        if (name.equals("melded"))
            return "Your current form has melded this slot into your body: it"
                 + " works again when you change back.";
        if (name.startsWith("(in use)"))
            return "Taken up by what you hold, for example a two-handed"
                 + " weapon that needs both hands.";
        return "Nothing worn here. Tap Items to find something to put on.";
    }

    private void godBox(String[] g, List<String[]> powers) {
        // G name stars line penance tile
        header("RELIGION");
        LinearLayout b = box(true);
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Bitmap bmp = tile(g[5]);
        if (bmp != null) {
            ImageView iv = new ImageView(getContext());
            BitmapDrawable d = new BitmapDrawable(getResources(), bmp);
            d.setFilterBitmap(false);
            iv.setImageDrawable(d);
            LayoutParams ilp = new LayoutParams(dp(36), dp(36));
            ilp.setMargins(0, 0, dp(8), 0);
            top.addView(iv, ilp);
        }
        LinearLayout words = new LinearLayout(getContext());
        words.setOrientation(VERTICAL);
        boolean hasGod = !g[1].isEmpty();
        int stars = num(g[2]);
        if (hasGod) {
            SpannableStringBuilder t = new SpannableStringBuilder();
            add(t, g[1], DCSSTheme.TEXT);
            if (stars >= 0) {
                add(t, "  " + repeat("★", stars), DCSSTheme.TITLE);
                add(t, repeat("☆", 6 - stars), PIP_OFF);
            }
            TextView name = text("", 16, DCSSTheme.TEXT, true);
            name.setText(t);
            words.addView(name);
        }
        words.addView(text(stars(g[3]), 12,
                "1".equals(g[4]) ? RED : DCSSTheme.TEXT_DIM, "1".equals(g[4])));
        top.addView(words, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        if (hasGod)
            top.addView(text("›", 20, DCSSTheme.TEXT_DIM, true));
        b.addView(top);
        if (hasGod) {
            tap(top, () -> {
                listener.closePanel();
                listener.mapTouch(9, 0, 0);
            });
            List<View> cells = new ArrayList<>();
            for (String[] p : powers)
                cells.add(powerBox(p));
            // powers 2 a row inside the god box
            for (int i = 0; i < cells.size(); i += 2) {
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(HORIZONTAL);
                int n = Math.min(2, cells.size() - i);
                for (int k = 0; k < n; k++) {
                    LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
                    lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                    row.addView(cells.get(i + k), lp);
                }
                b.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT,
                                                LayoutParams.WRAP_CONTENT));
            }
        }
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        content.addView(b, lp);
    }

    private View powerBox(String[] p) {
        // P name req tile unlocked desc
        LinearLayout b = new LinearLayout(getContext());
        b.setOrientation(HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(5), dp(4), dp(5), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#16130f"));
        bg.setStroke(dp(1), Color.parseColor("#3a3226"));
        bg.setCornerRadius(dp(6));
        b.setBackground(DCSSTheme.stateful(getContext(), bg));
        b.setMinimumHeight(dp(40));
        Bitmap bmp = tile(p[3]);
        View pic;
        if (bmp != null) {
            ImageView iv = new ImageView(getContext());
            BitmapDrawable d = new BitmapDrawable(getResources(), bmp);
            d.setFilterBitmap(false);
            iv.setImageDrawable(d);
            pic = iv;
        } else {
            TextView star = text("✦", 18, DCSSTheme.TITLE, true);
            star.setGravity(Gravity.CENTER);
            pic = star;
        }
        LayoutParams ilp = new LayoutParams(dp(28), dp(28));
        ilp.setMargins(0, 0, dp(6), 0);
        b.addView(pic, ilp);
        LinearLayout words = new LinearLayout(getContext());
        words.setOrientation(VERTICAL);
        TextView name = text(p[1], 12, DCSSTheme.TEXT, true);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        words.addView(text(stars(p[2]), 11, DCSSTheme.TITLE, false));
        b.addView(words, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        if (!"1".equals(p[4]))
            b.setAlpha(0.45f);
        tap(b, () -> showSheet(p[1], p[5]));
        return b;
    }

    private void noiseRow(int noise) {
        LinearLayout b = box(false);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.addView(text("Noise ⓘ", 12, DCSSTheme.TEXT_DIM, false));
        LinearLayout bar = new LinearLayout(getContext());
        bar.setOrientation(HORIZONTAL);
        int lit = noise < 0 ? 6 : (int) Math.ceil(Math.min(noise, 1000) * 6 / 1000.0);
        int colour = noise < 0 ? PURPLE : noise <= 333 ? GREEN
                   : noise <= 666 ? DCSSTheme.HP_WARN : RED;
        for (int i = 0; i < 6; i++) {
            View seg = new View(getContext());
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(2));
            g.setColor(i < lit ? colour : Color.parseColor("#3a3226"));
            seg.setBackground(g);
            LayoutParams sl = new LayoutParams(0, dp(7), 1f);
            sl.setMargins(dp(1), 0, dp(1), 0);
            bar.addView(seg, sl);
        }
        LayoutParams blp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        blp.setMargins(dp(8), 0, dp(8), 0);
        b.addView(bar, blp);
        String word = noise < 0 ? "silenced" : noise <= 333 ? "quiet"
                    : noise <= 666 ? "heard nearby" : noise < 1000 ? "loud" : "very loud";
        b.addView(text(word, 12, DCSSTheme.TEXT, true));
        b.setContentDescription("Noise: " + word);
        tap(b, () -> showSheet("Noise", "How loud your last action was. Every"
                + " monster within earshot hears it and comes to look, even ones"
                + " asleep or out of sight.\n\nWalking: silent. Fighting: some"
                + " noise. Breaking doors, shouting, loud spells: very loud.\n\n"
                + "The bar fills and turns from green to yellow to red as it"
                + " gets louder; purple means you are silenced (no sound at all)."));
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(34));
        lp.setMargins(dp(2), dp(8), dp(2), dp(2));
        content.addView(b, lp);
    }

    /** Status chips, wrapped into rows by width. */
    private void chips(List<String[]> status) {
        int avail = getResources().getDisplayMetrics().widthPixels - dp(20);
        LinearLayout row = null;
        int used = 0;
        for (String[] s : status) {
            int c = DCSS_COLOURS[Math.max(0, Math.min(15, num(s[2]) & 15))];
            if (c == Color.BLACK)
                c = Color.LTGRAY;
            TextView chip = text(s[1], 14, c, true);
            chip.setSingleLine(true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(11), 0, dp(11), 0);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#211d18"));
            bg.setStroke(dp(1), c);
            bg.setCornerRadius(dp(8));
            chip.setBackground(DCSSTheme.stateful(getContext(), bg));
            final String title = s[1];
            final String body = s[3];
            tap(chip, () -> showSheet(title, body));
            int w = (int) chip.getPaint().measureText(s[1]) + dp(22) + dp(6);
            if (row == null || used + w > avail) {
                row = new LinearLayout(getContext());
                row.setOrientation(HORIZONTAL);
                content.addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, dp(40)));
                used = 0;
            }
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(34));
            lp.setMargins(dp(2), dp(3), dp(4), dp(3));
            row.addView(chip, lp);
            used += w;
        }
    }

    // ---- tiles from the game's sheets (dat/tiles/<sheet>.png) ----

    private static final Map<String, BitmapRegionDecoder> decoders = new HashMap<>();
    private static final Map<String, Bitmap> tileCache = new HashMap<>();

    /** "sheet,sx,sy,ex,ey,ox,oy,w,h" -> the tile at its full size, or null. */
    private Bitmap tile(String ref) {
        if (ref == null || ref.isEmpty())
            return null;
        Bitmap cached = tileCache.get(ref);
        if (cached != null)
            return cached;
        String[] f = ref.split(",");
        if (f.length < 9)
            return null;
        try {
            BitmapRegionDecoder dec = decoders.get(f[0]);
            if (dec == null) {
                InputStream in = getContext().getAssets().open("dat/tiles/" + f[0] + ".png");
                dec = BitmapRegionDecoder.newInstance(in, false);
                in.close();
                decoders.put(f[0], dec);
            }
            int sx = num(f[1]), sy = num(f[2]), ex = num(f[3]), ey = num(f[4]);
            int ox = num(f[5]), oy = num(f[6]), w = num(f[7]), h = num(f[8]);
            if (ex <= sx || ey <= sy)
                return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            Bitmap part = dec.decodeRegion(new Rect(sx, sy, ex, ey), o);
            Bitmap full = Bitmap.createBitmap(Math.max(w, ex - sx + ox),
                    Math.max(h, ey - sy + oy), Bitmap.Config.ARGB_8888);
            new Canvas(full).drawBitmap(part, ox, oy, new Paint());
            part.recycle();
            if (tileCache.size() > 200)
                tileCache.clear();
            tileCache.put(ref, full);
            return full;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- small helpers ----

    private TextView text(String s, int sp, int colour, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextColor(colour);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        DCSSTheme.font(t, bold);
        return t;
    }

    private static void add(SpannableStringBuilder sb, String s, int colour) {
        int start = sb.length();
        sb.append(s);
        sb.setSpan(new ForegroundColorSpan(colour), start, sb.length(),
                   Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Will / Stealth values: the "have" pips gold, the rest dim and
     *  spaced so they read at a glance. Other values stay as they are. */
    private static CharSequence pipColours(String s) {
        if (!s.matches("[+\u00b7\u25cf\u25cb\u221e]+"))
            return s;
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean on = c == '+' || c == '\u25cf' || c == '\u221e';
            add(sb, String.valueOf(c), on ? DCSSTheme.TITLE : PIP_OFF);
            if (i + 1 < s.length())
                sb.append('\u200a'); // hair space between pips
        }
        return sb;
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++)
            b.append(s);
        return b.toString();
    }

    /** The game writes piety stars as '*'. */
    private static String stars(String s) {
        return s.replace('*', '★');
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
