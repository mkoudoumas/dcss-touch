package org.develz.crawl;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/*
 * Touch UI: button choice popup (touch-mapping/03-prompts.txt part D,
 * building block 1). Used for prompts that wait for one key, e.g. the
 * level-up stat choice and Nemelex card choice.
 *
 *  - Darkens the whole screen; taps outside the popup do nothing.
 *  - Buttons ignore taps for READY_DELAY_MS after the popup appears, and a
 *    touch only counts if the finger went down after that, so a player who
 *    is tapping fast in a fight cannot pick something by accident.
 *  - It stays up until the game hides it, so a wrong key can never leave
 *    the player without buttons.
 */
public class DCSSChoicePopup extends FrameLayout {

    public interface Sender {
        void send(String text);
    }

    private static final long READY_DELAY_MS = 500;
    private static final long REPEAT_GUARD_MS = 400;

    // button kinds (DCSSTheme): NORMAL actions, QUIET cancel / rare
    private static final DCSSTheme.Kind COLOR_BUTTON = DCSSTheme.Kind.NORMAL;
    private static final DCSSTheme.Kind COLOR_CANCEL = DCSSTheme.Kind.QUIET;

    private final Sender sender;
    private final LinearLayout panel;
    private final TextView titleView;
    private final LinearLayout buttons;
    private long readyAt = 0;
    private long lastSendAt = 0;
    private String cancelSend = null;

    public DCSSChoicePopup(Context context, Sender sender) {
        super(context);
        this.sender = sender;
        setBackgroundColor(DCSSTheme.DIM);
        setClickable(true); // swallow taps outside the panel
        setVisibility(View.GONE);

        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        panel.setPadding(pad, pad, pad, pad);
        panel.setBackground(DCSSTheme.panel(context, false));
        panel.setClickable(true);

        titleView = new TextView(context);
        titleView.setTextColor(DCSSTheme.TITLE);
        DCSSTheme.font(titleView, false);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        titleView.setGravity(Gravity.CENTER);
        titleView.setPadding(0, 0, 0, dp(12));
        panel.addView(titleView);

        buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(buttons);
        panel.addView(scroll);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.setMargins(dp(20), dp(20), dp(20), dp(20));
        addView(panel, lp);
    }

    /** Show the popup. Must be called on the UI thread. */
    public void showPopup(String title, String[] labels, String[] sends,
                          String cancelLabel, String cancelSend, boolean docked) {
        // Showing a docked bar again while it is up (a screen updating its
        // button labels) must not fade it or block taps again.
        final boolean refresh = docked && this.docked && isOpen();
        this.docked = docked;
        // Docked: no dimming, panel along the bottom, game screen visible
        setBackgroundColor(docked ? Color.TRANSPARENT : DCSSTheme.DIM);
        panel.setBackground(DCSSTheme.panel(getContext(), docked));
        // Docked: taps above the panel reach the game (e.g. to scroll)
        setClickable(!docked);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panel.getLayoutParams();
        lp.gravity = docked ? Gravity.BOTTOM : Gravity.CENTER;
        int m = docked ? 0 : dp(20);
        lp.setMargins(m, m, m, m);
        panel.setLayoutParams(lp);
        titleView.setText(title);
        titleView.setVisibility(title.isEmpty() ? View.GONE : View.VISIBLE);
        buttons.removeAllViews();
        if (docked) {
            buildBar(labels, sends, cancelLabel, cancelSend);
        } else if (isLetterGrid(labels)) {
            // many one-letter buttons (e.g. "Adjust to which letter?"):
            // a grid, 6 per row
            final int perRow = 6;
            LinearLayout row = null;
            int n = Math.min(labels.length, sends.length);
            for (int i = 0; i < n; i++) {
                if (i % perRow == 0) {
                    row = new LinearLayout(getContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    buttons.addView(row);
                }
                TextView b = makeButton(labels[i], sends[i], COLOR_BUTTON);
                b.setPadding(0, dp(8), 0, dp(8));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                blp.setMargins(dp(3), dp(3), dp(3), dp(3));
                b.setLayoutParams(blp);
                row.addView(b);
            }
            // fill the last row so the buttons keep their width
            for (int i = n; i % perRow != 0; i++) {
                View gap = new View(getContext());
                LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, 1, 1f);
                glp.setMargins(dp(3), dp(3), dp(3), dp(3));
                row.addView(gap, glp);
            }
            if (cancelLabel != null && !cancelLabel.isEmpty())
                buttons.addView(makeCancel(cancelLabel, cancelSend));
        } else if (hasHeadings(labels)) {
            int extras = buildSections(labels, sends);
            boolean hasCancel = cancelLabel != null && !cancelLabel.isEmpty();
            if (extras < labels.length) {
                // "#>": the buttons after it share the bottom row with Cancel
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBaselineAligned(false);
                for (int i = extras; i < labels.length && i < sends.length; i++)
                    addToRow(row, makeButton(labels[i], sends[i],
                                             DCSSTheme.kindOf(labels[i])));
                if (hasCancel)
                    addToRow(row, makeCancel(cancelLabel, cancelSend));
                buttons.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            } else if (hasCancel)
                buttons.addView(makeCancel(cancelLabel, cancelSend));
        } else {
            for (int i = 0; i < labels.length && i < sends.length; i++)
                buttons.addView(makeButton(labels[i], sends[i],
                                           DCSSTheme.kindOf(labels[i])));
            if (cancelLabel != null && !cancelLabel.isEmpty())
                buttons.addView(makeCancel(cancelLabel, cancelSend));
        }
        // The back gesture sends cancelSend, with or without a Cancel button
        this.cancelSend = (cancelSend == null || cancelSend.isEmpty()) ? null : cancelSend;
        if (refresh)
            return;
        readyAt = SystemClock.uptimeMillis() + READY_DELAY_MS;
        lastSendAt = 0;
        setVisibility(View.VISIBLE);
        bringToFront();
        // Fade the buttons in while they are not ready yet
        buttons.setAlpha(0.4f);
        buttons.animate().alpha(1f).setDuration(READY_DELAY_MS).start();
    }

    /** Hide the popup. Must be called on the UI thread. */
    public void hidePopup() {
        buttons.animate().cancel();
        setVisibility(View.GONE);
        buttons.removeAllViews();
        cancelSend = null;
    }

    public boolean isOpen() {
        return getVisibility() == View.VISIBLE;
    }

    private boolean docked = false;

    /** Pixels at the bottom of the screen covered by the docked bar. */
    public int bottomCoverPx() {
        return isOpen() && docked ? panel.getHeight() : 0;
    }

    /** Back gesture: sends cancelSend, if there is one. */
    public void onBack() {
        if (cancelSend != null)
            trySend(cancelSend, this);
    }

    private boolean isReady() {
        return isOpen() && SystemClock.uptimeMillis() >= readyAt;
    }

    private void trySend(String text, View v) {
        long now = SystemClock.uptimeMillis();
        if (!isReady() || now - lastSendAt < REPEAT_GUARD_MS)
            return;
        lastSendAt = now;
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        sender.send(text);
    }

    /*
     * Docked bar layout: the Cancel / Close button first, then the actions,
     * side by side, up to BAR_PER_ROW per row. Labels starting with "~" are
     * RARE actions: they go under a "More..." button that shows them in an
     * extra row (01-design-decisions section 16).
     */
    private static final int BAR_PER_ROW = 4;

    private void buildBar(String[] labels, String[] sends, String cancelLabel, String cancelSend) {
        java.util.List<TextView> main = new java.util.ArrayList<>();
        java.util.List<TextView> rare = new java.util.ArrayList<>();
        if (cancelLabel != null && !cancelLabel.isEmpty())
            main.add(makeCancel(cancelLabel, cancelSend));
        for (int i = 0; i < labels.length && i < sends.length; i++) {
            if (labels[i].startsWith("~"))
                rare.add(makeButton(labels[i].substring(1), sends[i], COLOR_CANCEL));
            else
                main.add(makeButton(labels[i], sends[i],
                                    DCSSTheme.kindOf(labels[i])));
        }
        final LinearLayout rareRows = new LinearLayout(getContext());
        rareRows.setOrientation(LinearLayout.VERTICAL);
        addRows(rareRows, rare);
        rareRows.setVisibility(View.GONE);
        if (!rare.isEmpty()) {
            TextView more = makeLocalButton("More\u2026", COLOR_CANCEL);
            more.setOnClickListener(v -> {
                rareRows.setVisibility(View.VISIBLE);
                v.setVisibility(View.GONE);
            });
            main.add(more);
        }
        buttons.addView(rareRows);
        addRows(buttons, main);
    }

    private void addRows(LinearLayout parent, java.util.List<TextView> list) {
        LinearLayout row = null;
        for (int i = 0; i < list.size(); i++) {
            if (i % BAR_PER_ROW == 0) {
                row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                // two-line labels: same height for all, no baseline shift
                row.setBaselineAligned(false);
                parent.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            TextView b = list.get(i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            b.setLayoutParams(lp);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            b.setPadding(dp(4), dp(8), dp(4), dp(8));
            row.addView(b);
        }
    }

    // Touch UI safety net: a long press on Cancel / Close opens the Keys
    // popup (DCSSKeys), except in the Keys popup itself
    private boolean keysOnCancel = true;

    public void setKeysOnCancel(boolean on) {
        keysOnCancel = on;
    }

    private TextView makeCancel(String label, String send) {
        TextView b = makeButton(label, send, COLOR_CANCEL);
        if (keysOnCancel)
            b.setTag(KEYS_HOLD);
        return b;
    }

    private static final Object KEYS_HOLD = new Object();

    /** A button that does something inside the popup (sends nothing). */
    private TextView makeLocalButton(String label, DCSSTheme.Kind color) {
        TextView b = makeButton(label, "", color);
        b.setOnTouchListener(null);
        b.setClickable(true);
        return b;
    }

    /*
     * Sections (the menu): a label "#Name" is a heading, not a button (its
     * send is ignored); the buttons under a heading go two per row.
     * Any label may start with "{icon}" (after a '*' / '!' kind mark): the
     * picture res/drawable-nodpi/dcss_ic_<icon>.png left of the text.
     */
    private static boolean hasHeadings(String[] labels) {
        for (String l : labels)
            if (l.length() > 1 && l.charAt(0) == '#')
                return true;
        return false;
    }

    /** A button in the bottom (Cancel) row: equal width, no icon room lost. */
    private void addToRow(LinearLayout row, TextView b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        row.addView(b, lp);
    }

    /** Lays out the sections; returns the index after which the labels
     *  go into the bottom row ("#>"), or labels.length. */
    private int buildSections(String[] labels, String[] sends) {
        LinearLayout row = null;
        int inRow = 0;
        int n = Math.min(labels.length, sends.length);
        for (int i = 0; i < n; i++) {
            if (labels[i].equals("#>")) {
                fillRow(row, inRow);
                return i + 1;
            }
            if (labels[i].length() > 1 && labels[i].charAt(0) == '#') {
                fillRow(row, inRow);
                row = null;
                buttons.addView(makeHeading(labels[i].substring(1)));
                continue;
            }
            if (row == null || inRow == 2) {
                fillRow(row, inRow);
                row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBaselineAligned(false);
                buttons.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                inRow = 0;
            }
            TextView b = makeButton(labels[i], sends[i], DCSSTheme.kindOf(labels[i]));
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setMinHeight(dp(52));
            b.setPadding(dp(10), dp(6), dp(6), dp(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            row.addView(b, lp);
            inRow++;
        }
        fillRow(row, inRow);
        return labels.length;
    }

    /** An odd button out keeps half the width: an empty cell beside it. */
    private void fillRow(LinearLayout row, int inRow) {
        if (row == null || inRow != 1)
            return;
        // the lone button sizes the row itself (a MATCH_PARENT button would
        // take the 1 px filler's height: a row squeezed flat)
        row.getChildAt(0).getLayoutParams().height = LinearLayout.LayoutParams.WRAP_CONTENT;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        row.addView(new View(getContext()), lp);
    }

    /** A section heading: gold text over a thin bronze line. */
    private View makeHeading(String text) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(3), dp(10), dp(3), dp(3));
        TextView h = new TextView(getContext());
        h.setText(text);
        h.setTextColor(DCSSTheme.TITLE);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        DCSSTheme.font(h, true);
        h.setLetterSpacing(0.06f);
        h.setPadding(dp(2), 0, dp(2), dp(3));
        box.addView(h);
        View line = new View(getContext());
        line.setBackgroundColor(Color.argb(140, 139, 109, 63));
        box.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        return box;
    }

    /** The "{icon}" at the start of a label, or null. */
    private static String iconOf(String text) {
        if (text.length() > 2 && text.charAt(0) == '{') {
            int end = text.indexOf('}');
            if (end > 1)
                return text.substring(1, end);
        }
        return null;
    }

    private android.graphics.drawable.Drawable iconDrawable(String name) {
        int id = getResources().getIdentifier("dcss_ic_" + name, "drawable",
                                              getContext().getPackageName());
        if (id == 0)
            return null;
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inScaled = false;
        android.graphics.drawable.BitmapDrawable d = new android.graphics.drawable.BitmapDrawable(
                getResources(), android.graphics.BitmapFactory.decodeResource(getResources(), id, o));
        d.setFilterBitmap(false); // pixel art: sharp, not blurred
        d.setBounds(0, 0, dp(30), dp(30));
        return d;
    }

    private static boolean isLetterGrid(String[] labels) {
        if (labels.length < 10)
            return false;
        for (String l : labels)
            if (l.length() != 1)
                return false;
        return true;
    }

    private TextView makeButton(String label, String send, DCSSTheme.Kind kind) {
        TextView b = new TextView(getContext());
        String text = DCSSTheme.stripKind(label);
        String icon = iconOf(text);
        if (icon != null) {
            text = text.substring(icon.length() + 2);
            android.graphics.drawable.Drawable d = iconDrawable(icon);
            if (d != null) {
                b.setCompoundDrawables(d, null, null, null);
                b.setCompoundDrawablePadding(dp(10));
            }
        }
        b.setText(text);
        b.setTextColor(DCSSTheme.textColor(kind));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        DCSSTheme.font(b, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(56));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        final android.graphics.drawable.Drawable normalBg =
                DCSSTheme.button(getContext(), kind);
        b.setBackground(normalBg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        final boolean[] armed = {false};
        final Runnable hold = () -> {
            // held long on Cancel / Close: the Keys popup, no tap
            armed[0] = false;
            b.setBackground(normalBg);
            b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            DCSSKeys.open();
        };
        b.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    armed[0] = isReady();
                    if (armed[0])
                        v.setBackground(DCSSTheme.pressed(getContext()));
                    if (v.getTag() == KEYS_HOLD)
                        v.postDelayed(hold, android.view.ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_UP:
                    v.removeCallbacks(hold);
                    v.setBackground(normalBg);
                    boolean inside = event.getX() >= 0 && event.getX() <= v.getWidth()
                            && event.getY() >= 0 && event.getY() <= v.getHeight();
                    if (armed[0] && inside)
                        trySend(send, v);
                    armed[0] = false;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(hold);
                    v.setBackground(normalBg);
                    armed[0] = false;
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
