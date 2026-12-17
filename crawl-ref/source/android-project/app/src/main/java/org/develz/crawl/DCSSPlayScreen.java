package org.develz.crawl;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.ViewConfiguration;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/*
 * Touch UI part 3: the play screen (touch-mapping/01-design-decisions.txt
 * sections 1, 2, 5 G1, 8, 10, 18). Laid over the game picture, only while
 * the game shows the plain map (the game says when: jniPlayScreen).
 *
 *   TOP BAR    : HP / MP / XP bars, stat line, place + gold, status effects,
 *                Look, Map and burger (menu) buttons.
 *   LOOK MODE  : the Look button toggles it (01-design-decisions 1, 10,
 *                13): one finger drags the map, pinch zooms, swipe-to-move
 *                is off, tap / long press work as usual. A Recenter button
 *                shows while it is on; leaving it recentres on you.
 *   AIMING BAR : while the game's aiming screen is up (04-targeting C),
 *                Cancel / Prev / Next / Options / FIRE replace the bottom
 *                bar; the map then works like look mode (tap = move the
 *                target, long press = describe, drag / pinch = pan / zoom).
 *   MAP BAR    : while the level map is up (05-map-screen.txt): Close,
 *                Level up / down, Go to... (travel menu), More..., TRAVEL
 *                (long press = travel menu). Tap = cursor, long press =
 *                tile menu (the game's), drag / pinch = pan / zoom.
 *   MAP        : swipe = move one step (8 directions, 45 degree slices),
 *                an arrow shows the direction while the finger is down,
 *                sliding back to the start cancels. Tap = nothing yet
 *                (select a tile comes later), never an action.
 *   LOG STRIP  : tap = message history (Ctrl-P).
 *   BOTTOM BAR : Inventory, Spells, Abilities, Fire, Explore, Fight, Wait.
 *
 * The game leaves room for the bars (it asks their height through
 * SDLActivity.jniTouchBarPx) and reports where it put the map and the log
 * (setGameLayout).
 */
public class DCSSPlayScreen extends FrameLayout {

    public interface Host {
        /** Type text into the game, see SDLActivity.sendGameInput. */
        void send(String text);
        /** Open the burger menu. */
        void openMenu();
        /** A touch on the map: 0 tap, 1 long press, 2 tap on the info strip. */
        void mapTouch(int kind, int x, int y);
        /** Look mode: 0 pan by (a, b) pixels, 1 zoom by factor a, 2 recentre. */
        void look(int op, float a, float b);
        /** A list of choices; each choice is typed into the game. */
        void showChoices(String title, String[] labels, String[] sends);
        /** The direction pad was turned on / off or moved: the game must
         *  lay out the play screen again (it asks padPx). */
        void relayout();
    }

    public static final int TOP_BAR_DP = 104;
    public static final int BOTTOM_BAR_DP = 64;

    private static final int SWIPE_MIN_DP = 28;
    private static final int COLOR_BAR = DCSSTheme.BAR;
    private static final int COLOR_BUTTON = Color.parseColor("#242424");

    // DCSS colour numbers 0-15 (BLACK ... WHITE) for status effects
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

    private final Host host;
    private final LinearLayout topBar;
    private final LinearLayout bottomBar;
    private final StatBar hpBar;
    private final StatBar mpBar;
    private final StatBar xpBar;
    private final TextView statLine;
    private final TextView statusLine;
    // the pull-down stats panel (01-design-decisions section 18)
    private View panelDim;
    private LinearLayout statsPanel;
    private final TextView[] panelValues = new TextView[9];
    private TextView panelWeapon, panelQuiver, panelStatus;
    private StatBar noiseBar;
    private final TextView infoStrip;
    // the action button under the info strip: the one thing to do where
    // you stand (main.cc _touch_here_action; 01-design-decisions 30)
    private final LinearLayout hereButton;
    private final ImageView hereIcon;
    private final TextView hereLabel;
    private int hereAction = 0;
    // icon per action code (main.cc touch_here_action, THA_NONE = 0)
    private static final int[] HERE_ICONS = {
        0, R.drawable.dcss_here_pickup, R.drawable.dcss_here_down,
        R.drawable.dcss_here_up, R.drawable.dcss_here_enter,
        R.drawable.dcss_here_leave, R.drawable.dcss_here_shop,
        R.drawable.dcss_here_pray, R.drawable.dcss_here_transporter,
    };
    private final View lookButton;
    private final View mapButton;
    private final LinearLayout aimBar;
    private final View fireButton;
    private boolean aimMode = false;
    private boolean mapMode = false;
    private final LinearLayout mapBar;
    private int aimFlags = 0;
    // aim flags from the game (syscalls.h jni_aim_info)
    public static final int AIM_LOOKING = 1, AIM_SELF = 2, AIM_QUIVER = 4,
                            AIM_OBJECTS = 8, AIM_DIRECTION = 16, AIM_SPELL = 32;
    private final View recentreButton;
    private final TextView lookHint;

    // ---- movement settings (burger menu > Movement settings) ----
    // Direction pad: 3 x 3 buttons beside the log; tap = step, hold (run
    // delay) = run, middle = wait / long press rest. While it is on,
    // swipe-to-move is off. Swipe-run (pad off): swipe and keep the finger
    // down for the run delay = run that way.
    // pad button size (dp): Large / Normal / Small, Large first (the size
    // the user tested on the phone)
    private static final int[] PAD_BUTTON_DPS = {54, 46, 40};
    private static final String[] PAD_SIZE_NAMES = {"Large", "Normal", "Small"};
    private int padSize; // index into PAD_BUTTON_DPS
    private static final int[] RUN_DELAYS_MS = {500, 1000, 1500, 2000};
    // ---- message log settings (burger menu > Message log) ----
    // height in lines while the pad is off (swipe moving), 10 by default
    // (user 2026-12-15); text size Small (the old size) / Normal / Large
    private static final int[] LOG_LINES = {5, 8, 10, 12, 15};
    private static final int LOG_LINES_DEFAULT = 10;
    private volatile int logLines;
    private static final String[] LOG_TEXT_NAMES = {"Small", "Normal", "Large"};
    private volatile int logText; // index into LOG_TEXT_NAMES
    private final android.content.SharedPreferences prefs;
    private volatile boolean padOn, padLeft;
    private boolean swipeRun;
    private int runDelayMs;
    private final LinearLayout pad;
    private TextView runButton; // in the stats panel (tap the top bar)
    private final Runnable swipeRunStart = this::onSwipeRunStart;
    private int swipeRunDir = -1;      // direction the run timer is for
    private long runStartedAt = 0;     // when we last started a run

    // where the game put things, in pixels of this view
    private int mapTop = -1, mapBottom = -1, msgTop = -1, msgBottom = -1;

    // swipe state
    private boolean tracking = false;
    private float downX, downY, curX, curY;
    private int swipeDir = -1;
    private boolean onMap = false;
    private final Runnable longPress = this::onLongPress;
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrowPath = new Path();

    // look mode state
    private boolean lookMode = false;
    private boolean panning = false;   // this touch is dragging the map
    private boolean scaling = false;   // a pinch happened during this touch
    private float lastX, lastY;        // last finger position sent as pan
    private float zoomPending = 1f;    // pinch factor not sent yet
    private final ScaleGestureDetector scaleDetector;

    public DCSSPlayScreen(Context context, Host host) {
        super(context);
        this.host = host;
        prefs = context.getSharedPreferences("touch_controls", Context.MODE_PRIVATE);
        padOn = prefs.getBoolean("pad_on", false);
        padLeft = prefs.getBoolean("pad_left", false);
        swipeRun = prefs.getBoolean("swipe_run", false);
        runDelayMs = prefs.getInt("run_delay_ms", 1000);
        logLines = validLogLines(prefs.getInt("log_lines", LOG_LINES_DEFAULT));
        logText = prefs.getInt("log_text", 0);
        if (logText < 0 || logText >= LOG_TEXT_NAMES.length)
            logText = 0;
        padSize = prefs.getInt("pad_size", 0);
        if (padSize < 0 || padSize >= PAD_BUTTON_DPS.length)
            padSize = 0;
        setWillNotDraw(false);
        setVisibility(View.GONE);
        arrowPaint.setColor(Color.argb(210, 238, 226, 198)); // DCSSTheme.TEXT
        arrowPaint.setStrokeWidth(dp(6));
        arrowPaint.setStrokeCap(Paint.Cap.ROUND);
        arrowPaint.setStyle(Paint.Style.STROKE);

        // ---- top bar ----
        topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setBackground(DCSSTheme.bar(context, false));
        topBar.setPadding(dp(6), dp(4), dp(6), dp(4));
        topBar.setClickable(true);
        topBar.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            setPanelOpen(statsPanel.getVisibility() != View.VISIBLE);
        });

        LinearLayout row1 = new LinearLayout(context);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout bars = new LinearLayout(context);
        bars.setOrientation(LinearLayout.VERTICAL);
        hpBar = new StatBar(context, DCSSTheme.HP_OK, "HP");
        mpBar = new StatBar(context, DCSSTheme.MP, "MP");
        xpBar = new StatBar(context, DCSSTheme.XL, "XL");
        bars.addView(hpBar, barParams());
        bars.addView(mpBar, barParams());
        bars.addView(xpBar, barParams());
        row1.addView(bars, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        recentreButton = topButton(0, "\u25CE", v -> {
            if (mapMode)
                host.send("@"); // the level map: cursor back to you
            else
                host.look(2, 0, 0);
        });
        recentreButton.setContentDescription("Recenter");
        recentreButton.setVisibility(View.GONE);
        row1.addView(recentreButton);
        lookButton = topButton(R.drawable.dcss_cmd_look, "Look",
                               v -> setLookMode(!lookMode));
        row1.addView(lookButton);
        mapButton = topButton(R.drawable.dcss_cmd_display_map, "Map", v -> send("X"));
        mapButton.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showTravelMenu(false);
            return true;
        });
        row1.addView(mapButton);
        row1.addView(topButton(0, "☰", v -> host.openMenu()));
        topBar.addView(row1);

        statLine = new TextView(context);
        statLine.setTextColor(DCSSTheme.TEXT);
        statLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        DCSSTheme.font(statLine, false);
        // numbers all one width, so the line does not jiggle as they change
        statLine.setFontFeatureSettings("lnum, tnum");
        statLine.setSingleLine(true);
        statLine.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(statLine);

        statusLine = new TextView(context);
        statusLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        DCSSTheme.font(statusLine, true);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(statusLine);

        addView(topBar, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(TOP_BAR_DP), Gravity.TOP));

        // ---- info strip: what is on the selected tile (tap = examine) ----
        infoStrip = new TextView(context);
        infoStrip.setTextColor(Color.WHITE);
        infoStrip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15); DCSSTheme.font(infoStrip, true);
        infoStrip.setMaxLines(3);
        infoStrip.setEllipsize(TextUtils.TruncateAt.END);
        infoStrip.setPadding(dp(12), dp(8), dp(12), dp(8));
        infoStrip.setBackgroundColor(Color.argb(215, 20, 20, 20));
        infoStrip.setVisibility(View.GONE);
        infoStrip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            host.mapTouch(2, 0, 0);
        });
        // ---- action button, top left of the map under the strip ----
        hereButton = new LinearLayout(context);
        hereButton.setOrientation(LinearLayout.VERTICAL);
        hereButton.setGravity(Gravity.CENTER);
        hereButton.setBackground(pressable(COLOR_BUTTON));
        hereButton.setElevation(dp(4));
        hereIcon = new ImageView(context);
        hereIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        hereButton.addView(hereIcon, new LinearLayout.LayoutParams(dp(34), dp(34)));
        hereLabel = new TextView(context);
        hereLabel.setTextColor(DCSSTheme.TEXT_DIM);
        DCSSTheme.font(hereLabel, true);
        hereLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hereLabel.setSingleLine(true);
        hereLabel.setGravity(Gravity.CENTER);
        hereButton.addView(hereLabel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        hereButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            setLookMode(false); // acting ends look mode
            host.mapTouch(7, 0, 0);
        });
        hereButton.setVisibility(View.GONE);

        // the strip and the button in one column: they move down together
        // when the strip takes two or three lines. Touches beside the
        // button go through to the map (the column is not clickable).
        LinearLayout topColumn = new LinearLayout(context);
        topColumn.setOrientation(LinearLayout.VERTICAL);
        topColumn.addView(infoStrip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams hbp = new LinearLayout.LayoutParams(dp(70), dp(62));
        hbp.setMargins(dp(6), dp(6), 0, 0);
        topColumn.addView(hereButton, hbp);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP);
        ilp.topMargin = dp(TOP_BAR_DP);
        addView(topColumn, ilp);

        // ---- look mode hint, under the top bar ----
        lookHint = new TextView(context);
        lookHint.setText("LOOK: drag to move the map, pinch to zoom");
        lookHint.setTextColor(DCSSTheme.TITLE);
        lookHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        DCSSTheme.font(lookHint, true);
        lookHint.setPadding(dp(14), dp(6), dp(14), dp(6));
        lookHint.setBackground(DCSSTheme.panel(context, false));
        lookHint.setElevation(dp(4));
        lookHint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hlp.topMargin = dp(TOP_BAR_DP + 6);
        addView(lookHint, hlp);

        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (!lookMode && !mapMode)
                    return false;
                scaling = true;
                zoomPending *= d.getScaleFactor();
                // the game zooms in steps: send when it is worth one
                if (zoomPending > 1.08f || zoomPending < 0.92f) {
                    host.look(1, zoomPending, 0);
                    zoomPending = 1f;
                }
                return true;
            }
        });
        scaleDetector.setQuickScaleEnabled(false);

        // ---- bottom bar ----
        bottomBar = new LinearLayout(context);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setBackground(DCSSTheme.bar(context, true));
        bottomBar.setPadding(dp(2), dp(3), dp(2), dp(3));
        bottomBar.setClickable(true);
        // Long presses (01-design-decisions section 22): Items = use an
        // item list, Spells = memorise, Fire = what to fire, Explore =
        // places on this level, Fight = fight without moving / stop level,
        // Wait = rest / wait N turns. The game-side ones go through
        // mapTouch kinds 3-6 (main.cc _touch_map).
        bottomBar.addView(nativeLongPress(
                bottomButton(R.drawable.dcss_cmd_inventory, "Items", "i", null), 4));
        bottomBar.addView(nativeLongPress(
                bottomButton(R.drawable.dcss_cmd_cast_spell, "Spells", "z", null), 3));
        bottomBar.addView(bottomButton(R.drawable.dcss_cmd_ability, "Abilities", "a", null));
        bottomBar.addView(bottomButton(R.drawable.dcss_cmd_fire, "Fire", "f", "Q"));
        bottomBar.addView(nativeLongPress(
                bottomButton(R.drawable.dcss_cmd_explore, "Explore", "o", null), 6));
        bottomBar.addView(nativeLongPress(
                bottomButton(R.drawable.dcss_cmd_autofight, "Fight", "\t", null), 5));
        View waitButton = bottomButton(R.drawable.dcss_cmd_waiting, "Wait", "s", null);
        waitButton.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            setLookMode(false);
            // 5 = rest (until healed; when healed it waits up to 100
            // turns); 0 N s = the game's "repeat command N times" with
            // wait. Both stop by themselves when a monster comes into view.
            host.showChoices("Rest or wait", new String[] {
                "*{resting}Rest until healed", "{waiting}Wait 10 turns",
                "{waiting}Wait 50 turns",
            }, new String[] { "5", "010s", "050s" });
            return true;
        });
        bottomBar.addView(waitButton);
        addView(bottomBar, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(BOTTOM_BAR_DP), Gravity.BOTTOM));

        // ---- direction pad (beside the log, above the bottom bar) ----
        pad = new LinearLayout(context);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setBackgroundColor(COLOR_BAR);
        pad.setPadding(dp(2), dp(2), dp(2), dp(2));
        pad.setClickable(true);
        String[] arrows = {"\u2196", "\u2191", "\u2197", "\u2190", "\u2022",
                           "\u2192", "\u2199", "\u2193", "\u2198"};
        // index into DIR_KEYS for each pad cell (-1 = the middle)
        int[] dirs = {5, 6, 7, 4, -1, 0, 3, 2, 1};
        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++)
                row.addView(padButton(arrows[r * 3 + c], dirs[r * 3 + c]));
            pad.addView(row);
        }
        addView(pad, padParams());

        // ---- aiming bar (replaces the bottom bar while aiming) ----
        aimBar = new LinearLayout(context);
        aimBar.setOrientation(LinearLayout.HORIZONTAL);
        aimBar.setBackground(DCSSTheme.bar(context, true));
        aimBar.setPadding(dp(2), dp(3), dp(2), dp(3));
        aimBar.setClickable(true);
        aimBar.addView(aimButton("Cancel", COLOR_BUTTON, 1f, v -> host.send("\u001b")));
        aimBar.addView(aimButton("\u25C0 Prev", COLOR_BUTTON, 1f, v -> host.send("-")));
        aimBar.addView(aimButton("Next \u25B6", COLOR_BUTTON, 1f, v -> host.send("+")));
        aimBar.addView(aimButton("More\u2026", COLOR_BUTTON, 1f, v -> showAimOptions()));
        fireButton = aimButton("FIRE", Color.parseColor("#b03a2e"), 1.6f, v -> host.send("\r"));
        aimBar.addView(fireButton);
        aimBar.setVisibility(View.GONE);
        addView(aimBar, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(BOTTOM_BAR_DP), Gravity.BOTTOM));

        // ---- map bar (replaces the bottom bar on the level map) ----
        mapBar = new LinearLayout(context);
        mapBar.setOrientation(LinearLayout.HORIZONTAL);
        mapBar.setBackground(DCSSTheme.bar(context, true));
        mapBar.setPadding(dp(2), dp(3), dp(2), dp(3));
        mapBar.setClickable(true);
        mapBar.addView(aimButton("Close", COLOR_BUTTON, 1f, v -> host.send("\u001b")));
        mapBar.addView(aimButton("Lvl \u25B2", COLOR_BUTTON, 1f, v -> host.send("[")));
        mapBar.addView(aimButton("Lvl \u25BC", COLOR_BUTTON, 1f, v -> host.send("]")));
        mapBar.addView(aimButton("Go to\u2026", COLOR_BUTTON, 1.1f, v -> showTravelMenu(true)));
        mapBar.addView(aimButton("More\u2026", COLOR_BUTTON, 1.1f, v -> showMapOptions()));
        View travel = aimButton("TRAVEL", COLOR_MAIN, 1.5f, v -> host.send("."));
        travel.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showTravelMenu(true);
            return true;
        });
        mapBar.addView(travel);
        mapBar.setVisibility(View.GONE);
        addView(mapBar, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(BOTTOM_BAR_DP), Gravity.BOTTOM));

        buildStatsPanel(context);
        updateMovementViews();
    }

    // ---- direction pad + swipe-run ----

    private View padButton(String label, int dir) {
        TextView b = new TextView(getContext());
        b.setText(label);
        b.setTextColor(DCSSTheme.TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, dir < 0 ? 22 : 26);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setBackground(rounded(COLOR_BUTTON));
        b.setContentDescription(dir < 0 ? "Wait (hold: rest)" : "Move (hold: run)");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(PAD_BUTTON_DPS[padSize]), dp(PAD_BUTTON_DPS[padSize]));
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        b.setLayoutParams(lp);
        // tap = step / wait; hold = run / rest (the hold fires while the
        // finger is still down, the lift then does nothing)
        final boolean[] held = {false};
        final Runnable hold = () -> {
            held[0] = true;
            b.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            b.setBackground(rounded(COLOR_BUTTON));
            if (dir < 0)
                send("5");
            else
                startRun(dir);
        };
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    held[0] = false;
                    stopRunIfAny();
                    v.setBackground(rounded(COLOR_PRESSED));
                    v.postDelayed(hold, dir < 0
                            ? ViewConfiguration.getLongPressTimeout() : runDelayMs);
                    return true;
                case MotionEvent.ACTION_UP:
                    v.removeCallbacks(hold);
                    v.setBackground(rounded(COLOR_BUTTON));
                    if (!held[0]) {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        setLookMode(false);
                        send(dir < 0 ? "s" : DIR_KEYS[dir]);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(hold);
                    v.setBackground(rounded(COLOR_BUTTON));
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    private FrameLayout.LayoutParams padParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | (padLeft ? Gravity.LEFT : Gravity.RIGHT));
        lp.bottomMargin = dp(BOTTOM_BAR_DP);
        return lp;
    }

    /** The pad's size in pixels (0 = no pad), for the game's layout:
     *  what 0 = width, 1 = height, 2 = 1 if it is on the left;
     *  3 = message log lines while the pad is off (not pixels);
     *  4 = message log text size (0 Small, 1 Normal, 2 Large). */
    public int padPx(int what) {
        if (what == 3)
            return logLines;
        if (what == 4)
            return logText;
        if (!padOn)
            return 0;
        int side = 3 * (PAD_BUTTON_DPS[padSize] + 4) + 4;
        return what == 2 ? (padLeft ? 1 : 0) : dp(side);
    }

    /** The game's run (Shift + direction): it stops by itself when a
     *  monster comes into view, at items, doors, stairs, when hurt. */
    private void startRun(int dir) {
        setLookMode(false);
        runStartedAt = android.os.SystemClock.uptimeMillis();
        send(DIR_KEYS[dir].toUpperCase());
    }

    /** A new touch stops a run we started (any key interrupts the game's
     *  run; Ctrl-R = redraw the screen, silent when nothing is running -
     *  Esc would print "Unknown command"). */
    private void stopRunIfAny() {
        if (runStartedAt == 0)
            return;
        if (android.os.SystemClock.uptimeMillis() - runStartedAt < 60000)
            host.send("\u0012");
        runStartedAt = 0;
    }

    private void onSwipeRunStart() {
        if (!tracking || swipeDir < 0 || swipeDir != swipeRunDir)
            return;
        tracking = false; // the lift does nothing now
        invalidate();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        startRun(swipeDir);
    }

    private void setSwipeRun(boolean on) {
        swipeRun = on;
        prefs.edit().putBoolean("swipe_run", on).apply();
        updateMovementViews();
    }

    private void updateMovementViews() {
        pad.setVisibility(padOn && !aimMode && !mapMode ? View.VISIBLE : View.GONE);
        pad.setLayoutParams(padParams());
        if (runButton != null) {
            // (only when swipes move you, i.e. the pad is off)
            ((View) runButton.getParent()).setVisibility(padOn ? View.GONE : View.VISIBLE);
            runButton.setText("Swipe and hold to run: " + (swipeRun ? "ON" : "OFF"));
            runButton.setBackground(pressable(swipeRun ? COLOR_MAIN : COLOR_BUTTON));
            runButton.setTextColor(DCSSTheme.textColor(swipeRun
                    ? DCSSTheme.Kind.PRIMARY : DCSSTheme.Kind.NORMAL));
        }
        // pad button size
        int size = dp(PAD_BUTTON_DPS[padSize]);
        for (int r = 0; r < pad.getChildCount(); r++) {
            LinearLayout row = (LinearLayout) pad.getChildAt(r);
            for (int c = 0; c < row.getChildCount(); c++) {
                View b = row.getChildAt(c);
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
                if (lp.width != size) {
                    lp.width = size;
                    lp.height = size;
                    b.setLayoutParams(lp);
                }
            }
        }
    }

    /** Burger menu > Movement settings. */
    private void showMovementMenu() {
        List<String> labels = new ArrayList<>();
        List<String> sends = new ArrayList<>();
        labels.add("Direction pad: " + (padOn ? "ON (turn off)" : "OFF (turn on)"));
        sends.add(MOVE_PAD);
        if (padOn) {
            labels.add("Pad side: " + (padLeft ? "LEFT (move right)" : "RIGHT (move left)"));
            sends.add(MOVE_SIDE);
            labels.add("Pad size: " + PAD_SIZE_NAMES[padSize] + " (change)");
            sends.add(MOVE_SIZE);
        } else {
            labels.add("Swipe and hold to run: " + (swipeRun ? "ON (turn off)" : "OFF (turn on)"));
            sends.add(MOVE_SWIPE_RUN);
        }
        labels.add("Run delay: " + (runDelayMs / 1000f) + " s (change)");
        sends.add(MOVE_DELAY);
        host.showChoices("Movement settings", labels.toArray(new String[0]),
                         sends.toArray(new String[0]));
    }

    /** Burger menu > Message log. */
    private void showLogMenu() {
        List<String> labels = new ArrayList<>();
        List<String> sends = new ArrayList<>();
        if (!padOn) {
            labels.add("Lines: " + logLines + " (change)");
            sends.add(LOG_LINES_MENU);
        }
        labels.add("Text size: " + LOG_TEXT_NAMES[logText] + " (change)");
        sends.add(LOG_TEXT_MENU);
        host.showChoices(padOn
                ? "Message log (lines: turn the direction pad off to choose)"
                : "Message log", labels.toArray(new String[0]),
                sends.toArray(new String[0]));
    }

    private static int validLogLines(int n) {
        for (int v : LOG_LINES)
            if (v == n)
                return n;
        return LOG_LINES_DEFAULT;
    }

    public static final String LOG_MENU = "\u0001log";
    private static final String LOG_LINES_MENU = "\u0001loglines";
    private static final String LOG_LINES_SET = "\u0001loglset";
    private static final String LOG_TEXT_MENU = "\u0001logtext";
    private static final String LOG_TEXT_SET = "\u0001logtset";
    public static final String MOVE_MENU = "\u0001move";
    private static final String MOVE_PAD = "\u0001mvpad";
    private static final String MOVE_SIDE = "\u0001mvside";
    private static final String MOVE_SWIPE_RUN = "\u0001mvswrun";
    private static final String MOVE_DELAY = "\u0001mvdelay";
    private static final String MOVE_SIZE = "\u0001mvsize";
    private static final String MOVE_SIZE_SET = "\u0001mvzset";
    private static final String MOVE_DELAY_SET = "\u0001mvdset";

    // ---- the stats panel: tap the top bar, it slides down over the map ----

    private void buildStatsPanel(Context context) {
        panelDim = new View(context);
        panelDim.setBackgroundColor(Color.argb(150, 0, 0, 0));
        panelDim.setClickable(true);
        panelDim.setOnClickListener(v -> setPanelOpen(false));
        panelDim.setVisibility(View.GONE);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        dlp.topMargin = dp(TOP_BAR_DP);
        addView(panelDim, dlp);

        statsPanel = new LinearLayout(context);
        statsPanel.setOrientation(LinearLayout.VERTICAL);
        statsPanel.setBackground(DCSSTheme.bar(context, false));
        statsPanel.setPadding(dp(12), dp(8), dp(12), 0);
        statsPanel.setClickable(true); // touches stop here
        String[][] labels = {
            {"AC", "EV", "SH"}, {"Str", "Int", "Dex"}, {"Place", "Time", "Gold"},
        };
        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                LinearLayout cell = new LinearLayout(context);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(dp(4), dp(4), dp(4), dp(4));
                TextView label = new TextView(context);
                label.setText(labels[r][c]);
                label.setTextColor(Color.parseColor("#9a9a9a"));
                label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12); DCSSTheme.font(label, false);
                cell.addView(label);
                TextView value = new TextView(context);
                value.setTextColor(Color.WHITE);
                value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
                DCSSTheme.font(value, true);
                value.setSingleLine(true);
                value.setEllipsize(TextUtils.TruncateAt.END);
                cell.addView(value);
                panelValues[r * 3 + c] = value;
                row.addView(cell, new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            }
            statsPanel.addView(row);
        }
        panelWeapon = panelLine(context, "Weapon");
        panelQuiver = panelLine(context, "Quiver");

        TextView noiseLabel = new TextView(context);
        noiseLabel.setText("Noise");
        noiseLabel.setTextColor(Color.parseColor("#9a9a9a"));
        noiseLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12); DCSSTheme.font(noiseLabel, false);
        noiseLabel.setPadding(dp(4), dp(8), dp(4), dp(2));
        statsPanel.addView(noiseLabel);
        noiseBar = new StatBar(context, Color.LTGRAY, "");
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(18));
        nlp.setMargins(dp(4), 0, dp(4), 0);
        statsPanel.addView(noiseBar, nlp);

        panelStatus = new TextView(context);
        panelStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        DCSSTheme.font(panelStatus, true);
        panelStatus.setPadding(dp(4), dp(10), dp(4), dp(2));
        statsPanel.addView(panelStatus);

        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(10), 0, dp(4));
        // % = the overview screen (resistances, equipment); @ = combat
        // numbers and status in the message log
        buttons.addView(aimButton("Character overview", COLOR_BUTTON, 1.2f, v -> {
            setPanelOpen(false);
            host.send("%");
        }));
        buttons.addView(aimButton("Combat info", COLOR_BUTTON, 1f, v -> {
            setPanelOpen(false);
            host.send("@");
        }));
        statsPanel.addView(buttons, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));

        // swipe-and-hold to run on / off (was a RUN button on the top bar)
        LinearLayout runRow = new LinearLayout(context);
        runRow.setOrientation(LinearLayout.HORIZONTAL);
        runRow.setPadding(0, dp(6), 0, dp(4));
        runButton = (TextView) aimButton("Swipe and hold to run: OFF", COLOR_BUTTON, 1f,
                                         v -> setSwipeRun(!swipeRun));
        runRow.addView(runButton);
        statsPanel.addView(runRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(58)));

        TextView handle = new TextView(context);
        handle.setText("\u25B2");
        handle.setTextColor(Color.parseColor("#9a9a9a"));
        handle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16); DCSSTheme.font(handle, true);
        handle.setGravity(Gravity.CENTER);
        handle.setPadding(0, dp(6), 0, dp(8));
        handle.setOnClickListener(v -> setPanelOpen(false));
        statsPanel.addView(handle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        statsPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP);
        plp.topMargin = dp(TOP_BAR_DP);
        addView(statsPanel, plp);
    }

    private TextView panelLine(Context context, String label) {
        TextView l = new TextView(context);
        l.setText(label);
        l.setTextColor(Color.parseColor("#9a9a9a"));
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12); DCSSTheme.font(l, false);
        l.setPadding(dp(4), dp(8), dp(4), 0);
        statsPanel.addView(l);
        TextView v = new TextView(context);
        v.setTextColor(Color.WHITE);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16); DCSSTheme.font(v, true);
        v.setPadding(dp(4), 0, dp(4), 0);
        statsPanel.addView(v);
        return v;
    }

    /** Open / close the stats panel. */
    public void setPanelOpen(boolean open) {
        if (statsPanel == null)
            return;
        if (open) {
            cancelSwipe();
            setLookMode(false);
        }
        int vis = open ? View.VISIBLE : View.GONE;
        if (statsPanel.getVisibility() == vis)
            return;
        if (open) {
            statsPanel.setTranslationY(-dp(40));
            statsPanel.setAlpha(0f);
            statsPanel.setVisibility(View.VISIBLE);
            statsPanel.animate().translationY(0).alpha(1f).setDuration(150).start();
        } else {
            statsPanel.animate().cancel();
            statsPanel.setVisibility(View.GONE);
        }
        panelDim.setVisibility(vis);
    }

    /** Back button: closes the panel if it is open. */
    public boolean closePanel() {
        if (statsPanel == null || statsPanel.getVisibility() != View.VISIBLE)
            return false;
        setPanelOpen(false);
        return true;
    }

    /** Height of a bar in pixels (what the game leaves free). */
    public static int barPx(Context context, boolean top) {
        float density = context.getResources().getDisplayMetrics().density;
        return Math.round((top ? TOP_BAR_DP : BOTTOM_BAR_DP) * density);
    }

    /** Where the game put the map and the log, in screen pixels. */
    public void setGameLayout(int mapTop, int mapBottom, int msgTop, int msgBottom) {
        this.mapTop = mapTop;
        this.mapBottom = mapBottom;
        this.msgTop = msgTop;
        this.msgBottom = msgBottom;
        updateGestureExclusion();
    }

    /** What the aiming bar may offer (bits AIM_*), sent before aiming starts. */
    public void setAimFlags(int flags) {
        aimFlags = flags;
    }

    /** The game's aiming screen (screen mode 3) / level map (mode 4)
     *  opened or closed. */
    public void setBarMode(boolean aim, boolean map) {
        if (aim == aimMode && map == mapMode)
            return;
        aimMode = aim;
        mapMode = map;
        updateHereButton();
        boolean on = aim || map;
        cancelSwipe();
        setPanelOpen(false);
        if (on) {
            setLookMode(false);
            setTileInfo("");
        }
        boolean looking = (aimFlags & AIM_LOOKING) != 0;
        boolean spell = (aimFlags & AIM_SPELL) != 0;
        fireButton.setVisibility(looking ? View.GONE : View.VISIBLE);
        if (fireButton instanceof TextView)
            ((TextView) fireButton).setText(spell ? "CAST" : "FIRE");
        bottomBar.setVisibility(on ? View.GONE : View.VISIBLE);
        aimBar.setVisibility(aim ? View.VISIBLE : View.GONE);
        mapBar.setVisibility(map ? View.VISIBLE : View.GONE);
        lookButton.setVisibility(on ? View.GONE : View.VISIBLE);
        mapButton.setVisibility(on ? View.GONE : View.VISIBLE);
        updateMovementViews();
        recentreButton.setVisibility(on || lookMode ? View.VISIBLE : View.GONE);
        lookHint.setText(map ? "MAP: drag, pinch, hold a tile for options"
                         : !aim ? "LOOK: drag to move the map, pinch to zoom"
                         : looking ? "LOOK: tap a tile to see what is there"
                         : spell ? "AIM: tap a target, then CAST"
                         : "AIM: tap a target, then FIRE");
        updateLookHint();
    }

    /** The travel menu (05-map-screen.txt A): from the map bar it closes
     *  the map first, then uses the game's travel command (G). */
    private void showTravelMenu(boolean fromMap) {
        String pre = fromMap ? ESC_THEN : "";
        host.showChoices("Travel", new String[] {
            "{find_downstair}Down one level", "{find_upstair}Up one level",
            "{travel}Last destination",
            "{goto_level}Go to level\u2026", "{find_stash}Find an item\u2026",
        }, new String[] {
            pre + "G>", pre + "G<", pre + "G\t", pre + "G", pre + "\u0006",
        });
    }

    private void showMapOptions() {
        host.showChoices("Map", new String[] {
            "Show on map\u2026", "Where would explore go?", "Add a level note",
            "Clear all exclusions", "Clear travel trail",
            "Forget level map", "Restore level map", "Help",
        }, new String[] {
            SHOW_MENU, "o", "!",
            ASK + "Clear every travel exclusion on this level?|Clear them|\u0005",
            "\u0003",
            ASK + "Forget the map of this level? (Restore level map brings it back.)|Forget it|\u0006",
            "\u0015", "?",
        });
    }

    /** Menu choices that start with \u0001 are ours, not keys for the game
     *  (SDLActivity's menu popup hands them here). */
    public void onMenuSentinel(String text) {
        if (text.equals(MOVE_MENU)) {
            showMovementMenu();
        } else if (text.equals(MOVE_PAD)) {
            padOn = !padOn;
            prefs.edit().putBoolean("pad_on", padOn).apply();
            cancelSwipe();
            updateMovementViews();
            host.relayout();
            showMovementMenu();
        } else if (text.equals(MOVE_SIDE)) {
            padLeft = !padLeft;
            prefs.edit().putBoolean("pad_left", padLeft).apply();
            updateMovementViews();
            host.relayout();
            showMovementMenu();
        } else if (text.equals(MOVE_SWIPE_RUN)) {
            setSwipeRun(!swipeRun);
            showMovementMenu();
        } else if (text.equals(MOVE_SIZE)) {
            String[] labels = new String[PAD_SIZE_NAMES.length];
            String[] sends = new String[PAD_SIZE_NAMES.length];
            for (int i = 0; i < PAD_SIZE_NAMES.length; i++) {
                labels[i] = PAD_SIZE_NAMES[i] + (i == padSize ? "  \u2713" : "");
                sends[i] = MOVE_SIZE_SET + i;
            }
            host.showChoices("Direction pad size", labels, sends);
        } else if (text.startsWith(MOVE_SIZE_SET)) {
            int s = num(text.substring(MOVE_SIZE_SET.length()));
            padSize = (s >= 0 && s < PAD_BUTTON_DPS.length) ? s : 0;
            prefs.edit().putInt("pad_size", padSize).apply();
            updateMovementViews();
            host.relayout();
            showMovementMenu();
        } else if (text.equals(MOVE_DELAY)) {
            String[] labels = new String[RUN_DELAYS_MS.length];
            String[] sends = new String[RUN_DELAYS_MS.length];
            for (int i = 0; i < RUN_DELAYS_MS.length; i++) {
                labels[i] = (RUN_DELAYS_MS[i] / 1000f) + " seconds"
                        + (RUN_DELAYS_MS[i] == runDelayMs ? "  \u2713" : "");
                sends[i] = MOVE_DELAY_SET + RUN_DELAYS_MS[i];
            }
            host.showChoices("Hold this long to run", labels, sends);
        } else if (text.startsWith(MOVE_DELAY_SET)) {
            runDelayMs = num(text.substring(MOVE_DELAY_SET.length()));
            if (runDelayMs <= 0)
                runDelayMs = 1000;
            prefs.edit().putInt("run_delay_ms", runDelayMs).apply();
            showMovementMenu();
        } else if (text.equals(LOG_MENU)) {
            showLogMenu();
        } else if (text.equals(LOG_LINES_MENU)) {
            String[] labels = new String[LOG_LINES.length];
            String[] sends = new String[LOG_LINES.length];
            for (int i = 0; i < LOG_LINES.length; i++) {
                labels[i] = LOG_LINES[i] + " lines"
                        + (LOG_LINES[i] == LOG_LINES_DEFAULT ? " (default)" : "")
                        + (LOG_LINES[i] == logLines ? "  \u2713" : "");
                sends[i] = LOG_LINES_SET + LOG_LINES[i];
            }
            host.showChoices("Message log lines", labels, sends);
        } else if (text.startsWith(LOG_LINES_SET)) {
            logLines = validLogLines(num(text.substring(LOG_LINES_SET.length())));
            prefs.edit().putInt("log_lines", logLines).apply();
            host.relayout();
            showLogMenu();
        } else if (text.equals(LOG_TEXT_MENU)) {
            String[] labels = new String[LOG_TEXT_NAMES.length];
            String[] sends = new String[LOG_TEXT_NAMES.length];
            for (int i = 0; i < LOG_TEXT_NAMES.length; i++) {
                labels[i] = LOG_TEXT_NAMES[i] + (i == 0 ? " (default)" : "")
                        + (i == logText ? "  \u2713" : "");
                sends[i] = LOG_TEXT_SET + i;
            }
            host.showChoices("Message log text size", labels, sends);
        } else if (text.startsWith(LOG_TEXT_SET)) {
            int t = num(text.substring(LOG_TEXT_SET.length()));
            logText = (t >= 0 && t < LOG_TEXT_NAMES.length) ? t : 0;
            prefs.edit().putInt("log_text", logText).apply();
            host.relayout();
            showLogMenu();
        } else if (text.equals(DIRECTION_MENU)) {
            String[][] d = directionChoices();
            host.showChoices("Fire in a direction", d[0], d[1]);
        } else if (text.equals(SHOW_MENU)) {
            // the map's "find" keys: each use jumps to the next one
            host.showChoices("Show on map", new String[] {
                "You", "Up stairs", "Down stairs", "Portals", "Traps",
                "Altars", "Waypoints", "Exclusions", "Remembered items",
            }, new String[] {"@", "<", ">", "\\", "^", "_", "W", "E", "I"});
        } else if (text.startsWith(ASK)) {
            // question|button|key: ask before sending the key
            String[] p = text.substring(ASK.length()).split("\\|", 3);
            host.showChoices(p[0], new String[] {p[1]}, new String[] {p[2]});
        } else if (text.startsWith(ESC_THEN)) {
            host.send("\u001b");
            host.send(text.substring(ESC_THEN.length()));
        }
    }

    public static final String SHOW_MENU = "\u0001show";
    public static final String ESC_THEN = "\u0001esc";
    public static final String ASK = "\u0001ask";

    private void showAimOptions() {
        List<String> labels = new ArrayList<>();
        List<String> sends = new ArrayList<>();
        boolean looking = (aimFlags & AIM_LOOKING) != 0;
        if (looking) {
            labels.add("Travel there");
            sends.add(".");
        }
        if (!looking) {
            labels.add("Stop at the target square");
            sends.add(".");
            labels.add((aimFlags & AIM_SPELL) != 0 ? "Cast anyway (out of range)"
                                                   : "Fire anyway (out of range)");
            sends.add("!");
        }
        if ((aimFlags & AIM_DIRECTION) != 0) {
            labels.add((aimFlags & AIM_SPELL) != 0 ? "Cast in a direction\u2026"
                                                   : "Fire in a direction\u2026");
            sends.add(DIRECTION_MENU);
        }
        if ((aimFlags & AIM_SELF) != 0) {
            labels.add("Target yourself");
            sends.add("r");
        }
        if ((aimFlags & AIM_OBJECTS) != 0) {
            labels.add("Next object");
            sends.add("'");
        }
        if ((aimFlags & AIM_QUIVER) != 0) {
            labels.add("Next ammo / action");
            sends.add(")");
            labels.add("Choose ammo / action\u2026");
            sends.add("Q");
        }
        labels.add("List of targets");
        sends.add("\u0018");
        labels.add("Help");
        sends.add("?");
        host.showChoices(looking ? "Look" : "Aiming",
                         labels.toArray(new String[0]), sends.toArray(new String[0]));
    }

    /** Sent by the aiming options to open the 8 directions (SDLActivity). */
    public static final String DIRECTION_MENU = "\u0001dir";

    /** The 8 directions to fire in, as the game's Shift + direction keys. */
    public static String[][] directionChoices() {
        return new String[][] {
            {"\u2196 Up-left", "\u2191 Up", "\u2197 Up-right", "\u2190 Left",
             "\u2192 Right", "\u2199 Down-left", "\u2193 Down", "\u2198 Down-right"},
            {"Y", "K", "U", "H", "L", "B", "J", "N"},
        };
    }

    /** Turn look mode on / off; off recentres the map on you. */
    public void setLookMode(boolean on) {
        if (on == lookMode)
            return;
        lookMode = on;
        cancelSwipe();
        lookButton.setBackground(rounded(on ? COLOR_MAIN : COLOR_BUTTON));
        recentreButton.setVisibility(on || aimMode || mapMode ? View.VISIBLE : View.GONE);
        updateLookHint();
        updateHereButton();
        if (!on)
            host.look(2, 0, 0);
    }

    /** The action button: icon code from the game (0 = none) + label. */
    public void setHereAction(int action, String label) {
        hereAction = action > 0 && action < HERE_ICONS.length ? action : 0;
        if (hereAction > 0) {
            hereIcon.setImageDrawable(pixelArt(HERE_ICONS[hereAction]));
            hereLabel.setText(label);
            hereButton.setContentDescription(label);
        }
        updateHereButton();
    }

    private void updateHereButton() {
        hereButton.setVisibility(hereAction > 0 && !lookMode && !aimMode && !mapMode
                                 ? View.VISIBLE : View.GONE);
    }

    private void updateLookHint() {
        lookHint.setVisibility((lookMode || aimMode || mapMode)
                               && infoStrip.getVisibility() != View.VISIBLE
                               ? View.VISIBLE : View.GONE);
    }

    /** Show / hide the whole play screen. Must be called on the UI thread. */
    public void setActive(boolean active) {
        if (!active) {
            cancelSwipe();
            setPanelOpen(false);
            setTileInfo("");
        }
        setVisibility(active ? View.VISIBLE : View.GONE);
    }

    /** New stats from the game (see touch_push_stats in syscalls.cc). */
    public void setStats(String stats) {
        String[] f = stats.split("\n", -1);
        if (f.length < 18)
            return;
        int hp = num(f[0]), hpMax = num(f[1]), mp = num(f[2]), mpMax = num(f[3]);
        int xl = num(f[4]), xp = num(f[5]);
        hpBar.set(hp, hpMax, "HP " + hp + "/" + hpMax);
        hpBar.setFill(hp * 4 <= hpMax ? DCSSTheme.HP_DANGER
                      : hp * 2 <= hpMax ? DCSSTheme.HP_WARN
                      : DCSSTheme.HP_OK);
        mpBar.setVisibility(mpMax > 0 ? View.VISIBLE : View.GONE);
        mpBar.set(mp, mpMax, "MP " + mp + "/" + mpMax);
        xpBar.set(Math.max(xp, 0), 100, xp < 0 ? "XL " + xl : "XL " + xl + "  " + xp + "%");
        // (proportional font: wider gaps between the groups, dim names
        // and bright numbers, so it reads at a glance)
        final String in = "\u2002", between = "\u2003\u2003";
        String[][] stat = {
            {"AC ", f[6], in}, {"EV ", f[7], in}, {"SH ", f[8], between},
            {"Str ", f[9], in}, {"Int ", f[10], in}, {"Dex ", f[11], between},
            {"", f[12], between}, {"$", f[13], ""}};
        SpannableStringBuilder line = new SpannableStringBuilder();
        for (String[] s : stat) {
            int start = line.length();
            line.append(s[0]);
            line.setSpan(new ForegroundColorSpan(DCSSTheme.TEXT_DIM), start,
                         line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            line.append(s[1]).append(s[2]);
        }
        statLine.setText(line);

        String[] cells = {f[6], f[7], f[8], f[9], f[10], f[11], f[12],
                          f[14].replaceFirst("^\\S+ ", ""), "$" + f[13]};
        for (int i = 0; i < 9; i++)
            panelValues[i].setText(cells[i]);
        ((TextView) ((LinearLayout) panelValues[7].getParent()).getChildAt(0))
                .setText(f[14].startsWith("Turns") ? "Turns" : "Time");
        panelWeapon.setText(f[15]);
        panelQuiver.setText(f[16]);
        int noise = num(f[17]);
        if (noise < 0) {
            noiseBar.setFill(Color.parseColor("#8e4f92"));
            noiseBar.set(1000, 1000, "Silenced");
        } else {
            noiseBar.setFill(noise <= 333 ? Color.parseColor("#7d766a")
                             : noise <= 666 ? DCSSTheme.HP_WARN
                             : noise < 1000 ? DCSSTheme.HP_DANGER
                             : Color.parseColor("#8e4f92"));
            noiseBar.set(noise, 1000, noise <= 333 ? "quiet"
                         : noise <= 666 ? "may be heard nearby"
                         : noise < 1000 ? "loud" : "very loud");
        }

        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 18; i < f.length; i++) {
            int space = f[i].indexOf(' ');
            if (space < 0)
                continue;
            int colour = num(f[i].substring(0, space));
            String text = f[i].substring(space + 1);
            if (sb.length() > 0)
                sb.append("  ");
            int start = sb.length();
            sb.append(text);
            int c = DCSS_COLOURS[Math.max(0, Math.min(15, colour & 15))];
            if (c == Color.BLACK)
                c = Color.LTGRAY;
            sb.setSpan(new ForegroundColorSpan(c), start, sb.length(),
                       Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        statusLine.setText(sb);
        panelStatus.setText(sb.length() > 0 ? sb : "No status effects");
        panelStatus.setTextColor(Color.parseColor("#9a9a9a"));
    }

    /** Info strip text for the selected tile; "" hides it. */
    public void setTileInfo(String text) {
        if (text == null || text.isEmpty()) {
            infoStrip.setVisibility(View.GONE);
            updateLookHint();
            return;
        }
        // "\u0001Here: ..." = what is on your own tile (main.cc Here strip);
        // a tap examines the tile either way
        boolean here = text.charAt(0) == '\u0001';
        if (here)
            text = text.substring(1);
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        if (here)
            sb.setSpan(new ForegroundColorSpan(DCSSTheme.TITLE), 0,
                       Math.min(5, sb.length()), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = sb.length();
        sb.append("   \u24D8 tap for details");
        sb.setSpan(new ForegroundColorSpan(Color.parseColor("#9a9a9a")), start,
                   sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        infoStrip.setText(sb);
        infoStrip.setVisibility(View.VISIBLE);
        updateLookHint();
    }

    // ---- touches on the map and the log strip ----

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (lookMode || aimMode || mapMode)
            return lookTouch(event);
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stopRunIfAny();
                tracking = true;
                downX = curX = x;
                downY = curY = y;
                swipeDir = -1;
                swipeRunDir = -1;
                removeCallbacks(swipeRunStart);
                onMap = mapTop >= 0 && y >= mapTop && y < mapBottom;
                removeCallbacks(longPress);
                if (onMap)
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!tracking)
                    return true;
                curX = x;
                curY = y;
                if (padOn) {
                    // the pad moves you: a drag is neither a step nor a tap
                    if (Math.hypot(x - downX, y - downY) > dp(SWIPE_MIN_DP)) {
                        cancelSwipe();
                    }
                    return true;
                }
                swipeDir = direction(curX - downX, curY - downY);
                if (swipeDir >= 0)
                    removeCallbacks(longPress); // it is a swipe
                if (swipeRun && swipeDir != swipeRunDir) {
                    // (re)start the hold timer for this direction
                    removeCallbacks(swipeRunStart);
                    swipeRunDir = swipeDir;
                    if (swipeDir >= 0)
                        postDelayed(swipeRunStart, runDelayMs);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (!tracking)
                    return true;
                tracking = false;
                removeCallbacks(longPress);
                removeCallbacks(swipeRunStart);
                int dir = padOn ? -1 : direction(x - downX, y - downY);
                invalidate();
                if (dir >= 0) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    send(DIR_KEYS[dir]);
                } else if (msgTop >= 0 && downY >= msgTop && downY <= msgBottom) {
                    // tap on the log strip: message history
                    send("\u0010");
                } else if (onMap) {
                    // tap on the map: select the tile (never an action)
                    host.mapTouch(0, Math.round(downX), Math.round(downY));
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                cancelSwipe();
                return true;
            default:
                // a second finger cancels the swipe
                if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN)
                    cancelSwipe();
                return true;
        }
    }

    /** Look mode: drag = pan, pinch = zoom, tap / long press as usual. */
    private boolean lookTouch(MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                tracking = true;
                panning = false;
                scaling = false;
                zoomPending = 1f;
                downX = lastX = x;
                downY = lastY = y;
                swipeDir = -1;
                onMap = mapTop >= 0 && y >= mapTop && y < mapBottom;
                removeCallbacks(longPress);
                if (onMap)
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
                // a pinch: no tap, no long press, and the drag restarts
                // from wherever the fingers are next (no jump)
                removeCallbacks(longPress);
                scaling = true;
                lastX = Float.NaN;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!tracking || !onMap)
                    return true;
                if (event.getPointerCount() > 1 || scaleDetector.isInProgress()) {
                    lastX = Float.NaN;
                    return true;
                }
                if (!panning && !scaling
                        && Math.hypot(x - downX, y - downY)
                           < ViewConfiguration.get(getContext()).getScaledTouchSlop())
                    return true;
                if (!panning) {
                    panning = true;
                    removeCallbacks(longPress);
                    if (!scaling) {
                        // follow the finger from where it went down
                        lastX = downX;
                        lastY = downY;
                    }
                }
                if (!Float.isNaN(lastX))
                    host.look(0, x - lastX, y - lastY);
                lastX = x;
                lastY = y;
                return true;
            case MotionEvent.ACTION_UP:
                if (!tracking)
                    return true;
                tracking = false;
                removeCallbacks(longPress);
                if (panning || scaling)
                    return true;
                if (msgTop >= 0 && downY >= msgTop && downY <= msgBottom) {
                    if (!aimMode && !mapMode)
                        send("\u0010");
                }
                else if (onMap)
                    host.mapTouch(0, Math.round(downX), Math.round(downY));
                return true;
            case MotionEvent.ACTION_CANCEL:
                cancelSwipe();
                return true;
            default:
                return true;
        }
    }

    private void onLongPress() {
        if (!tracking || swipeDir >= 0)
            return;
        tracking = false; // the lift does nothing now
        invalidate();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        host.mapTouch(1, Math.round(downX), Math.round(downY));
    }

    private void cancelSwipe() {
        removeCallbacks(longPress);
        removeCallbacks(swipeRunStart);
        swipeRunDir = -1;
        tracking = false;
        swipeDir = -1;
        invalidate();
    }

    // right, down-right, down, down-left, left, up-left, up, up-right
    private static final String[] DIR_KEYS = {"l", "n", "j", "b", "h", "y", "k", "u"};

    /** 8-way direction of a swipe, or -1 if it is too short. */
    private int direction(float dx, float dy) {
        if (Math.hypot(dx, dy) < dp(SWIPE_MIN_DP))
            return -1;
        double angle = Math.toDegrees(Math.atan2(dy, dx)); // screen y is down
        int slice = (int) Math.round(angle / 45.0);
        return ((slice % 8) + 8) % 8;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!tracking || swipeDir < 0)
            return;
        // arrow from the touch point in the chosen direction
        double a = Math.toRadians(swipeDir * 45.0);
        float len = dp(56);
        float ex = downX + (float) Math.cos(a) * len;
        float ey = downY + (float) Math.sin(a) * len;
        canvas.drawLine(downX, downY, ex, ey, arrowPaint);
        float head = dp(16);
        arrowPath.reset();
        arrowPath.moveTo(ex + (float) Math.cos(a + 2.6) * head, ey + (float) Math.sin(a + 2.6) * head);
        arrowPath.lineTo(ex, ey);
        arrowPath.lineTo(ex + (float) Math.cos(a - 2.6) * head, ey + (float) Math.sin(a - 2.6) * head);
        canvas.drawPath(arrowPath, arrowPaint);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed)
            updateGestureExclusion();
    }

    // Keep Android's edge back gesture off the map, so a swipe that starts
    // near the edge moves instead of going back (01-design-decisions 11).
    private void updateGestureExclusion() {
        if (Build.VERSION.SDK_INT < 29 || getWidth() == 0)
            return;
        int top = mapTop >= 0 ? mapTop : dp(TOP_BAR_DP);
        int bottom = mapBottom >= 0 ? mapBottom : getHeight() - dp(BOTTOM_BAR_DP);
        int edge = dp(48);
        List<Rect> rects = new ArrayList<>();
        rects.add(new Rect(0, top, edge, bottom));
        rects.add(new Rect(getWidth() - edge, top, getWidth(), bottom));
        setSystemGestureExclusionRects(rects);
    }

    // ---- helpers ----

    private void send(String text) {
        // (the game clears a selected tile once a turn passes and puts
        // the Here strip back: main.cc _touch_here_refresh)
        host.send(text);
    }

    private LinearLayout.LayoutParams barParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(18));
        lp.setMargins(0, dp(1), dp(4), dp(1));
        return lp;
    }

    private View topButton(int icon, String label, View.OnClickListener click) {
        View v;
        if (icon != 0) {
            ImageView iv = new ImageView(getContext());
            iv.setImageDrawable(pixelArt(icon));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setPadding(dp(6), dp(6), dp(6), dp(6));
            iv.setContentDescription(label);
            v = iv;
        } else {
            TextView tv = new TextView(getContext());
            tv.setText(label);
            tv.setTextColor(DCSSTheme.TEXT);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            tv.setGravity(Gravity.CENTER);
            v = tv;
        }
        v.setBackground(pressable(COLOR_BUTTON));
        v.setOnClickListener(x -> {
            x.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            click.onClick(x);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(52), dp(52));
        lp.setMargins(dp(3), 0, 0, 0);
        v.setLayoutParams(lp);
        return v;
    }

    private View aimButton(String label, int color, float weight, View.OnClickListener click) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextColor(color == COLOR_BUTTON ? DCSSTheme.TEXT
                        : color == COLOR_MAIN
                        ? DCSSTheme.textColor(DCSSTheme.Kind.PRIMARY) : Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        DCSSTheme.font(tv, true);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setBackground(pressable(color));
        tv.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            click.onClick(v);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, weight);
        lp.setMargins(dp(2), 0, dp(2), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    /** Long press = a game-side menu (mapTouch kind). */
    private View nativeLongPress(View b, int kind) {
        b.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            setLookMode(false);
            host.mapTouch(kind, 0, 0);
            return true;
        });
        return b;
    }

    private View bottomButton(int icon, String label, String tap, String longPress) {
        LinearLayout b = new LinearLayout(getContext());
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        b.setBackground(pressable(COLOR_BUTTON));
        ImageView iv = new ImageView(getContext());
        iv.setImageDrawable(pixelArt(icon));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.addView(iv, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextColor(DCSSTheme.TEXT_DIM);
        DCSSTheme.font(tv, true);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        b.addView(tv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        b.setContentDescription(label);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            setLookMode(false); // acting ends look mode
            send(tap);
        });
        if (longPress != null) {
            b.setOnLongClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                setLookMode(false);
                send(longPress);
                return true;
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** Game tile art, scaled up without blurring. */
    private BitmapDrawable pixelArt(int res) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        Bitmap bmp = BitmapFactory.decodeResource(getResources(), res, o);
        BitmapDrawable d = new BitmapDrawable(getResources(), bmp);
        d.setFilterBitmap(false);
        d.setAntiAlias(false);
        return d;
    }

    // (DCSSTheme: the plain button colour is stone with a bronze edge, the
    // held-down grey is the theme's pressed look, others keep their colour)
    private static final int COLOR_PRESSED = Color.parseColor("#3a3a3a");
    // the theme's gold "main choice" button (TRAVEL, a switch that is on)
    private static final int COLOR_MAIN = Color.parseColor("#4f3c1b");

    private GradientDrawable rounded(int color) {
        if (color == COLOR_BUTTON)
            return DCSSTheme.button(getContext(), DCSSTheme.Kind.NORMAL);
        if (color == COLOR_PRESSED)
            return DCSSTheme.pressed(getContext());
        if (color == COLOR_MAIN)
            return DCSSTheme.button(getContext(), DCSSTheme.Kind.PRIMARY);
        return DCSSTheme.coloured(getContext(), color);
    }

    /** A clickable view's background: shows itself pressed while held. */
    private android.graphics.drawable.Drawable pressable(int color) {
        return DCSSTheme.stateful(getContext(), rounded(color));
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

    /** A filled bar with a text label on it (HP, MP, XP). */
    private static class StatBar extends View {
        private final Paint back = new Paint();
        private final Paint fill = new Paint();
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float frac = 0;
        private String label;

        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF box = new android.graphics.RectF();
        private final android.graphics.Path clip = new android.graphics.Path();
        private int color;
        private final float density;

        StatBar(Context context, int color, String label) {
            super(context);
            this.label = label;
            this.color = color;
            density = context.getResources().getDisplayMetrics().density;
            back.setColor(Color.parseColor("#211d18"));
            back.setAntiAlias(true);
            fill.setColor(color);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(1f, density));
            edge.setColor(Color.parseColor("#6a5636"));
            text.setColor(DCSSTheme.TEXT);
            text.setShadowLayer(2 * density, 0, density * 0.5f, Color.BLACK);
            text.setTypeface(DCSSTheme.bold(context));
            text.setFontFeatureSettings("lnum");
            text.setTextSize(12 * context.getResources().getDisplayMetrics().scaledDensity);
        }

        void set(int value, int max, String label) {
            frac = max > 0 ? Math.max(0f, Math.min(1f, value / (float) max)) : 0f;
            this.label = label;
            invalidate();
        }

        void setFill(int color) {
            this.color = color;
            invalidate();
        }

        /** A colour made lighter (f > 0) or darker (f < 0). */
        private static int shade(int c, float f) {
            float r = Color.red(c), g = Color.green(c), b = Color.blue(c);
            if (f > 0) {
                r += (255 - r) * f; g += (255 - g) * f; b += (255 - b) * f;
            } else {
                r *= 1 + f; g *= 1 + f; b *= 1 + f;
            }
            return Color.rgb(Math.round(r), Math.round(g), Math.round(b));
        }

        // DCSSTheme: a gauge with a soft light-to-dark shade, rounded,
        // with a bronze edge
        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float r = 3 * density, e = edge.getStrokeWidth() / 2f;
            box.set(e, e, w - e, h - e);
            c.drawRoundRect(box, r, r, back);
            c.save();
            clip.reset();
            clip.addRoundRect(box, r, r, android.graphics.Path.Direction.CW);
            c.clipPath(clip);
            fill.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                    new int[] { shade(color, 0.22f), color, shade(color, -0.35f) },
                    new float[] { 0f, 0.45f, 1f },
                    android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w * frac, h, fill);
            c.restore();
            c.drawRoundRect(box, r, r, edge);
            float ty = h / 2f - (text.descent() + text.ascent()) / 2f;
            c.drawText(label, h / 3f, ty, text);
        }
    }
}
