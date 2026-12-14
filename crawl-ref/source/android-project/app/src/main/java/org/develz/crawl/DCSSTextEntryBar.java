package org.develz.crawl;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/*
 * Touch UI: text entry (touch-mapping/07-text-entry.txt, must-do 1g).
 * Shown while the game reads typed text, so Enter and Esc are never needed.
 *
 *  - WORDS: a slim bar at the TOP of the screen (the phone keyboard covers
 *    the bottom) with Cancel, Keyboard (re-open the phone keyboard after
 *    the player closed it) and OK.
 *  - NUMBERS: our number pad along the bottom: 0-9, minus, backspace,
 *    a decimal point when the game accepts one, Cancel and OK.
 *
 * The game decides when it opens and closes (SDLActivity.jniTextEntry).
 */
public class DCSSTextEntryBar extends FrameLayout {

    public interface Listener {
        /** Text to type: "\r" = OK (Enter), "\u001b" = Cancel (Esc),
         *  "\b" = backspace, anything else = characters. */
        void send(String text);
        /** The player wants the phone keyboard back. */
        void showKeyboard();
    }

    public static final int MODE_NONE = 0;
    public static final int MODE_TEXT = 1;
    public static final int MODE_NUMBER = 2;
    public static final int MODE_DECIMAL = 3;

    private static final DCSSTheme.Kind COLOR_KEY = DCSSTheme.Kind.NORMAL;
    private static final DCSSTheme.Kind COLOR_OK = DCSSTheme.Kind.PRIMARY;
    private static final DCSSTheme.Kind COLOR_CANCEL = DCSSTheme.Kind.QUIET;

    private final Listener listener;
    private final LinearLayout textPanel; // question (if any) + textBar
    private final TextView promptView;
    private final LinearLayout textBar;
    private final LinearLayout numberPad;
    private final TextView decimalKey;
    private int mode = MODE_NONE;

    public DCSSTextEntryBar(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setClickable(false); // the game screen stays usable around the bars
        setVisibility(View.GONE);

        // Words: top bar
        textBar = new LinearLayout(context);
        textBar.setOrientation(LinearLayout.HORIZONTAL);
        textBar.setBackground(panelBackground());
        textBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        textBar.setClickable(true);
        TextView cancel = makeKey("Cancel", "\u001b", COLOR_CANCEL);
        DCSSKeys.attachLongPress(cancel); // safety net: any key
        textBar.addView(cancel);
        TextView keyboard = makeKey("Keyboard", "", COLOR_KEY);
        keyboard.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            listener.showKeyboard();
        });
        textBar.addView(keyboard);
        textBar.addView(makeKey("OK", "\r", COLOR_OK));
        // The question being answered, when the game asks it in the log
        // at the bottom (the phone keyboard would cover it there)
        textPanel = new LinearLayout(context);
        textPanel.setOrientation(LinearLayout.VERTICAL);
        textPanel.setBackground(panelBackground());
        textPanel.setClickable(true);
        promptView = new TextView(context);
        promptView.setTextColor(DCSSTheme.TITLE);
        DCSSTheme.font(promptView, false);
        promptView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        promptView.setPadding(dp(12), dp(10), dp(12), dp(2));
        promptView.setVisibility(View.GONE);
        textPanel.addView(promptView);
        textBar.setBackground(null);
        textPanel.addView(textBar);
        addView(textPanel, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Numbers: bottom pad
        numberPad = new LinearLayout(context);
        numberPad.setOrientation(LinearLayout.VERTICAL);
        numberPad.setBackground(panelBackground());
        numberPad.setPadding(dp(4), dp(4), dp(4), dp(4));
        numberPad.setClickable(true);
        numberPad.addView(row(makeKey("1", "1", COLOR_KEY), makeKey("2", "2", COLOR_KEY),
                makeKey("3", "3", COLOR_KEY), makeKey("⌫", "\b", COLOR_CANCEL)));
        numberPad.addView(row(makeKey("4", "4", COLOR_KEY), makeKey("5", "5", COLOR_KEY),
                makeKey("6", "6", COLOR_KEY), makeKey("−", "-", COLOR_KEY)));
        decimalKey = makeKey(".", ".", COLOR_KEY);
        numberPad.addView(row(makeKey("7", "7", COLOR_KEY), makeKey("8", "8", COLOR_KEY),
                makeKey("9", "9", COLOR_KEY), decimalKey));
        TextView padCancel = makeKey("Cancel", "\u001b", COLOR_CANCEL);
        DCSSKeys.attachLongPress(padCancel);
        numberPad.addView(row(padCancel,
                makeKey("0", "0", COLOR_KEY), makeKey("OK", "\r", COLOR_OK)));
        addView(numberPad, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
    }

    /** Must be called on the UI thread. */
    public void setMode(int newMode) {
        mode = newMode;
        textPanel.setVisibility(mode == MODE_TEXT ? View.VISIBLE : View.GONE);
        if (mode != MODE_TEXT)
            setPrompt("");
        numberPad.setVisibility(mode == MODE_NUMBER || mode == MODE_DECIMAL
                                ? View.VISIBLE : View.GONE);
        decimalKey.setVisibility(mode == MODE_DECIMAL ? View.VISIBLE : View.INVISIBLE);
        setVisibility(mode == MODE_NONE ? View.GONE : View.VISIBLE);
        if (mode != MODE_NONE)
            bringToFront();
    }

    /** The question to show above the buttons; "" hides it. */
    public void setPrompt(String text) {
        boolean show = text != null && !text.trim().isEmpty();
        promptView.setText(show ? text.trim() : "");
        promptView.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    public int getMode() {
        return mode;
    }

    /** Pixels at the top of `below` (the game picture) covered by the
     *  words bar, 0 when it is hidden. */
    public int topCoverPx(View below) {
        if (mode != MODE_TEXT || below == null || textPanel.getHeight() == 0)
            return 0;
        int[] bar = new int[2], game = new int[2];
        textPanel.getLocationOnScreen(bar);
        below.getLocationOnScreen(game);
        return Math.max(0, bar[1] + textPanel.getHeight() - game[1]);
    }

    /** Pixels at the bottom of the screen covered by the number pad. */
    public int bottomCoverPx() {
        return (mode == MODE_NUMBER || mode == MODE_DECIMAL) ? numberPad.getHeight() : 0;
    }

    private LinearLayout row(TextView... keys) {
        LinearLayout r = new LinearLayout(getContext());
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (TextView k : keys)
            r.addView(k);
        return r;
    }

    private TextView makeKey(String label, String send, DCSSTheme.Kind color) {
        TextView b = new TextView(getContext());
        b.setText(label);
        b.setTextColor(DCSSTheme.textColor(color));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        DCSSTheme.font(b, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(56));
        b.setBackground(DCSSTheme.stateful(getContext(), color));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        if (!send.isEmpty()) {
            b.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                listener.send(send);
            });
        }
        return b;
    }

    private GradientDrawable panelBackground() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(DCSSTheme.PANEL);
        bg.setStroke(dp(1), DCSSTheme.PANEL_BORDER);
        return bg;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
