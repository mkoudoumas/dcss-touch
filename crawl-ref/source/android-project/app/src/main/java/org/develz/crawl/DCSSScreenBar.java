package org.develz.crawl;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Html;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.widget.LinearLayout;
import android.widget.TextView;

/*
 * Touch UI (touch-mapping/06-menus.txt N7): the SCREEN BAR at the bottom of
 * every game menu / popup. Close (Esc) plus one button per "[key] label"
 * hint the screen prints as small text (e.g. "[!] buy|examine items" in a
 * shop). The game sends the buttons with setKeys (syscalls.cc
 * touch_screen_keys_set); labels may hold <u>..</u> for the current choice
 * of a switch. Up to PER_ROW buttons a row, Close first.
 */
public class DCSSScreenBar extends LinearLayout {

    public interface Sender {
        void send(String text);
    }

    private static final int PER_ROW = 4;
    private static final DCSSTheme.Kind COLOR_CLOSE = DCSSTheme.Kind.QUIET;
    private static final DCSSTheme.Kind COLOR_KEY = DCSSTheme.Kind.NORMAL;

    private final Sender sender;
    private String[] labels = new String[0];
    private String[] sends = new String[0];

    public DCSSScreenBar(Context context, Sender sender) {
        super(context);
        this.sender = sender;
        setOrientation(VERTICAL);
        setBackground(DCSSTheme.bar(context, true));
        setPadding(dp(4), dp(4), dp(4), dp(4));
        rebuild();
    }

    private boolean closeShown = true;

    /** Hide Close on a screen where Esc must not be sent (the start menu).
     *  UI thread. */
    public void setCloseShown(boolean shown) {
        if (shown == closeShown)
            return;
        closeShown = shown;
        rebuild();
    }

    /** New buttons for the screen on top (empty = only Close). UI thread. */
    public void setKeys(String[] labels, String[] sends) {
        this.labels = labels == null ? new String[0] : labels;
        this.sends = sends == null ? new String[0] : sends;
        rebuild();
    }

    private void rebuild() {
        removeAllViews();
        int n = Math.min(labels.length, sends.length);
        LinearLayout row = null;
        int placed = 0;
        for (int i = closeShown ? -1 : 0; i < n; i++, placed++) {
            if (placed % PER_ROW == 0) {
                row = new LinearLayout(getContext());
                row.setOrientation(HORIZONTAL);
                row.setBaselineAligned(false);
                addView(row, new LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT));
            }
            // Enter (accept, buy marked items...) is the main action: gold
            TextView b = i < 0 ? closeButton()
                               : makeButton(capitalised(labels[i]), sends[i],
                                            "\r".equals(sends[i])
                                                ? DCSSTheme.Kind.PRIMARY : COLOR_KEY);
            row.addView(b);
        }
        // a lone Close stretches over the whole bar, like before
    }

    /** "accept (2 chosen)" -> "Accept (2 chosen)" (the game's hints are
     *  lower case; a label starting with markup is left alone). */
    private static String capitalised(String label) {
        if (label.isEmpty() || !Character.isLowerCase(label.charAt(0)))
            return label;
        return Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

    /** Close (Esc); a long press opens the Keys popup (DCSSKeys). */
    private TextView closeButton() {
        TextView b = makeButton("Close", "\u001b", COLOR_CLOSE);
        DCSSKeys.attachLongPress(b);
        return b;
    }

    private TextView makeButton(String label, String send, DCSSTheme.Kind color) {
        TextView b = new TextView(getContext());
        if (label.contains("<"))
            b.setText(fromHtml(label));
        else
            b.setText(label.replace("&lt;", "<").replace("&amp;", "&"));
        b.setTextColor(DCSSTheme.textColor(color));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        DCSSTheme.font(b, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));
        b.setPadding(dp(4), dp(4), dp(4), dp(4));
        b.setBackground(DCSSTheme.stateful(getContext(), color));
        LayoutParams lp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            sender.send(send);
        });
        return b;
    }

    @SuppressWarnings("deprecation")
    private static CharSequence fromHtml(String html) {
        if (android.os.Build.VERSION.SDK_INT >= 24)
            return Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY);
        return Html.fromHtml(html);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
