package org.develz.crawl;

import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.View;

/*
 * Touch UI safety net (01-design-decisions section 25): a popup that can
 * send ANY key to the game, for a screen or question that has no button
 * for what it needs. Opened from the menu ("Keys...") and by a long press
 * on any Close / Cancel button (screen bar, popups, text entry bar).
 * One key per opening: the popup closes after sending it.
 */
public final class DCSSKeys {

    public interface Sender {
        void send(String text);
    }

    private static DCSSChoicePopup popup;
    private static Sender sender;

    private static final String PAGE = "\u0003page:";
    private static final String CLOSE = "\u0003close";

    private DCSSKeys() {}

    /** Make the popup (once, by the activity) and add it to the screen. */
    public static DCSSChoicePopup create(Context context, Sender send) {
        sender = send;
        popup = new DCSSChoicePopup(context, DCSSKeys::onChoice);
        popup.setKeysOnCancel(false);
        return popup;
    }

    public static boolean isOpen() {
        return popup != null && popup.isOpen();
    }

    /** The back gesture while the popup is open: close it. */
    public static void onBack() {
        if (popup != null)
            popup.hidePopup();
    }

    /** Long press = open the Keys popup (for Close / Cancel buttons). */
    public static void attachLongPress(View v) {
        v.setOnLongClickListener(x -> {
            x.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            open();
            return true;
        });
    }

    public static void open() {
        showPage("main");
    }

    private static void onChoice(String text) {
        if (text.startsWith(PAGE)) {
            showPage(text.substring(PAGE.length()));
            return;
        }
        popup.hidePopup();
        if (text.equals(CLOSE) || sender == null)
            return;
        sender.send(text);
    }

    private static void showPage(String page) {
        if (popup == null)
            return;
        popup.bringToFront();
        switch (page) {
            case "lower":
                grid("Send which letter?", "abcdefghijklmnopqrstuvwxyz", false);
                break;
            case "upper":
                grid("Send which capital letter?", "ABCDEFGHIJKLMNOPQRSTUVWXYZ", false);
                break;
            case "num":
                grid("Send which number?", "1234567890", false);
                break;
            case "sym":
                grid("Send which symbol?", "<>@%,:|;^#=?!$\"{}[]()\\'`~&+-*/._", false);
                break;
            case "ctrl":
                grid("Ctrl + which letter?", "abcdefghijklmnopqrstuvwxyz", true);
                break;
            default:
                popup.showPopup("Send a key to the game", new String[] {
                    "#Common keys",
                    "Esc (cancel)", "Enter (confirm)",
                    "y (yes)", "n (no)",
                    "Space", "Tab",
                    "Backspace", "? (help)",
                    "#Arrows",
                    "◀ Left", "Right ▶",
                    "▲ Up", "▼ Down",
                    "#More keys",
                    "Letters a–z…", "Letters A–Z…",
                    "Numbers 0–9…", "Symbols…",
                    "Ctrl + letter…",
                }, new String[] {
                    "",
                    "\u001b", "\r",
                    "y", "n",
                    " ", "\u0002tab",
                    "\b", "?",
                    "",
                    "\u0002left", "\u0002right",
                    "\u0002up", "\u0002down",
                    "",
                    PAGE + "lower", PAGE + "upper",
                    PAGE + "num", PAGE + "sym",
                    PAGE + "ctrl",
                }, "Close", CLOSE, false);
        }
    }

    /** A grid of one-character buttons (6 a row), Back to the main page. */
    private static void grid(String title, String chars, boolean ctrl) {
        int n = chars.length();
        String[] labels = new String[n];
        String[] sends = new String[n];
        for (int i = 0; i < n; i++) {
            char c = chars.charAt(i);
            labels[i] = String.valueOf(c);
            // Ctrl + letter = the control character (Ctrl-A = 1 ...)
            sends[i] = ctrl ? String.valueOf((char) (c - 'a' + 1)) : String.valueOf(c);
        }
        popup.showPopup(title, labels, sends, "◀ Back", PAGE + "main", false);
    }
}
