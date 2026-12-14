package org.develz.crawl;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

public class DCSSLauncher extends AppCompatActivity {

    public final static String TAG = "LAUNCHER";

    private static final String INIT_FILE = "/init.txt";

    // Crawl's init file
    private File initFile;

    // Android options
    private SharedPreferences preferences;

    // Current keyboard type
    private int keyboardOption;

    // Extra keyboard options
    private int extraKeyboardOption;


    // Keyboard size in pixels
    private float keyboardSizePx;

    // Default keyboard size in dp
    private int defaultKbSizeDp;

    // Screen density
    private float density;


    // Full screen
    private boolean fullScreen;

    // Touch UI: vibrate on danger (--more-- pauses)
    private boolean vibrateDanger;

    // Touch UI: Menu size (index into MENU_SIZE_PERCENT)
    // (stored as "menu_size_v2"; the old "menu_size" was Small 85 / Normal
    // 100 / Large 125 / Extra large 150)
    private static final int[] MENU_SIZE_PERCENT = {100, 150, 200, 300};
    private int menuSizeOption;

    // Touch UI: Row spacing (index into ROW_PAD_DP): the room added above
    // and below the text of a menu row (rows are never under 48 dp)
    private static final int[] ROW_PAD_DP = {16, 40, 72};
    private int rowSpacingOption;

    // Touch UI (01-design-decisions section 24): the launcher in the
    // game's look (DCSSTheme): logo, a big Play, the display settings,
    // Past characters and Advanced... The old on-screen keyboards
    // (Virtual keyboard, Extra directional pad) are under Advanced... and
    // Disabled unless the player turns them on (the touch UI has its own
    // controls); Keyboard size keeps its stored value, with no setting.
    private FrameLayout root;
    private DCSSChoicePopup popup;
    private TextView textSizeValue, rowSpacingValue;
    private View fullScreenSwitch2, vibrateSwitch;

    @Override
    protected void onCreate(Bundle savedInstanceState) {

        super.onCreate(savedInstanceState);

        boolean isTV = getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);

        preferences = getPreferences(Context.MODE_PRIVATE);
        // the old keyboards: Disabled unless turned on under Advanced...
        keyboardOption = preferences.getInt("keyboard", 0);
        extraKeyboardOption = preferences.getInt("extra_keyboard", 0);
        fullScreen = preferences.getBoolean("full_screen", true);
        vibrateDanger = preferences.getBoolean("vibrate_danger", true);
        if (!preferences.contains("menu_size_v2")) {
            // Old choice: Small / Normal -> Normal, Large / Extra large
            // (125 / 150) -> Large (150)
            int old = preferences.getInt("menu_size", 1);
            preferences.edit().putInt("menu_size_v2", old >= 2 ? 1 : 0).apply();
        }
        menuSizeOption = preferences.getInt("menu_size_v2", 0);
        rowSpacingOption = preferences.getInt("row_spacing", 1);
        if (rowSpacingOption < 0 || rowSpacingOption >= ROW_PAD_DP.length)
            rowSpacingOption = 1;
        if (menuSizeOption < 0 || menuSizeOption >= MENU_SIZE_PERCENT.length)
            menuSizeOption = 0;

        density = getResources().getDisplayMetrics().density;
        defaultKbSizeDp = Math.round(getResources().getDimension(R.dimen.key_height) / density);
        keyboardSizePx = preferences.getInt("keyboard_size", defaultKbSizeDp) * density;

        buildScreen();

        // Create the init file if needed
        initFile = new File(getExternalFilesDir(null)+INIT_FILE);
        resetInitFile(false);

        // TV users get a warning
        if (isTV) {
            boolean shown = preferences.getBoolean("tv_warning_shown", false);
            if (!shown) {
                AlertDialog.Builder builder = new AlertDialog.Builder(DCSSLauncher.this);
                builder.setMessage(R.string.tv_warning);
                builder.setCancelable(false);
                builder.setNegativeButton(R.string.ok, (dialog, which) -> {
                    dialog.cancel();
                });
                builder.create().show();
                preferences.edit().putBoolean("tv_warning_shown", true).apply();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (savedLine != null)
            savedLine.setText(savedCharacters());
    }

    private TextView savedLine;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildScreen() {
        root = new FrameLayout(this);
        // dark, with a faint warm glow behind the logo
        GradientDrawable bg = new GradientDrawable();
        bg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        bg.setColors(new int[] { Color.parseColor("#2c2216"), Color.parseColor("#0c0a08") });
        bg.setGradientCenter(0.5f, 0.12f);
        bg.setGradientRadius(getResources().getDisplayMetrics().widthPixels * 0.75f);
        root.setBackground(bg);
        root.setKeepScreenOn(true);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(24), dp(18), dp(16));
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setAdjustViewBounds(true);
        logo.setContentDescription(getString(R.string.app_name));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.setMargins(dp(8), dp(24), dp(8), dp(28));
        col.addView(logo, llp);

        TextView play = button("Play", DCSSTheme.Kind.PRIMARY, 26);
        play.setMinHeight(dp(64));
        play.setOnClickListener(this::startGame);
        col.addView(play, fullWidth(0));

        savedLine = new TextView(this);
        savedLine.setTextColor(DCSSTheme.TEXT_DIM);
        savedLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        DCSSTheme.font(savedLine, false);
        savedLine.setGravity(Gravity.CENTER);
        savedLine.setPadding(dp(8), dp(8), dp(8), dp(4));
        savedLine.setText(savedCharacters());
        col.addView(savedLine, fullWidth(0));

        col.addView(heading("Display"));
        String[] sizes = getResources().getStringArray(R.array.menu_size_options);
        String[] spacings = getResources().getStringArray(R.array.row_spacing_options);
        textSizeValue = valueRow(col, "Text size", sizes[menuSizeOption],
                v -> choose("Text size", sizes, "size"));
        rowSpacingValue = valueRow(col, "Row spacing", spacings[rowSpacingOption],
                v -> choose("Row spacing", spacings, "spacing"));
        fullScreenSwitch2 = switchRow(col, "Full screen", fullScreen, on -> {
            fullScreen = on;
            preferences.edit().putBoolean("full_screen", fullScreen).apply();
        });
        vibrateSwitch = switchRow(col, "Vibrate on danger", vibrateDanger, on -> {
            vibrateDanger = on;
            preferences.edit().putBoolean("vibrate_danger", vibrateDanger).apply();
        });

        col.addView(heading("More"));
        LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.HORIZONTAL);
        more.setBaselineAligned(false);
        TextView past = button("Past characters", DCSSTheme.Kind.NORMAL, 17);
        past.setOnClickListener(this::openMorgue);
        TextView adv = button("Advanced\u2026", DCSSTheme.Kind.QUIET, 17);
        adv.setOnClickListener(v -> showAdvanced());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        half.setMargins(0, 0, dp(4), 0);
        more.addView(past, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        half2.setMargins(dp(4), 0, 0, 0);
        more.addView(adv, half2);
        col.addView(more, fullWidth(dp(4)));

        View spacer = new View(this);
        col.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));
        TextView version = new TextView(this);
        version.setText("Dungeon Crawl Stone Soup 0.35 \u00b7 touch edition");
        version.setTextColor(Color.parseColor("#6e6555"));
        version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        DCSSTheme.font(version, false);
        version.setGravity(Gravity.CENTER);
        version.setPadding(0, dp(28), 0, dp(4));
        col.addView(version, fullWidth(0));

        // popups (choices, Advanced...) in the game's style
        popup = new DCSSChoicePopup(this, this::onPopup);
        root.addView(popup, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    private String choosing = "";

    private void showAdvanced() {
        choosing = "";
        String[] kbd = getResources().getStringArray(R.array.keyboard_options);
        String[] extra = getResources().getStringArray(R.array.extra_keyboard_options);
        popup.showPopup("Advanced", new String[] {
                "Edit init file (game options)", "Mods (game data files)",
                "Virtual keyboard: " + kbd[clamp(keyboardOption, kbd.length)],
                "Extra directional pad: " + extra[clamp(extraKeyboardOption, extra.length)]
            }, new String[] { "init", "mods", "kbd", "extra" },
            "Close", "close", false);
    }

    private static int clamp(int i, int n) {
        return i < 0 || i >= n ? 0 : i;
    }

    private void choose(String title, String[] options, String what) {
        choosing = what;
        String[] sends = new String[options.length];
        int current = what.equals("size") ? menuSizeOption
                    : what.equals("kbd") ? keyboardOption
                    : what.equals("extra") ? extraKeyboardOption
                    : rowSpacingOption;
        String[] labels = new String[options.length];
        for (int i = 0; i < options.length; i++) {
            sends[i] = Integer.toString(i);
            labels[i] = (i == current ? "*" : "") + options[i];
        }
        popup.showPopup(title, labels, sends, "Close", "close", false);
    }

    private void onPopup(String text) {
        popup.hidePopup();
        if (text.equals("init")) {
            editInitFile(null);
            return;
        }
        if (text.equals("mods")) {
            openMods(null);
            return;
        }
        if (text.equals("kbd")) {
            choose("Virtual keyboard",
                   getResources().getStringArray(R.array.keyboard_options), "kbd");
            return;
        }
        if (text.equals("extra")) {
            choose("Extra directional pad",
                   getResources().getStringArray(R.array.extra_keyboard_options), "extra");
            return;
        }
        int i;
        try {
            i = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return; // Close
        }
        if (choosing.equals("size") && i >= 0 && i < MENU_SIZE_PERCENT.length) {
            menuSizeOption = i;
            preferences.edit().putInt("menu_size_v2", i).apply();
            textSizeValue.setText(getResources().getStringArray(R.array.menu_size_options)[i]);
        } else if (choosing.equals("spacing") && i >= 0 && i < ROW_PAD_DP.length) {
            rowSpacingOption = i;
            preferences.edit().putInt("row_spacing", i).apply();
            rowSpacingValue.setText(getResources().getStringArray(R.array.row_spacing_options)[i]);
        } else if (choosing.equals("kbd")) {
            keyboardOption = i;
            preferences.edit().putInt("keyboard", i).apply();
            showAdvanced(); // back to Advanced, showing the new value
        } else if (choosing.equals("extra")) {
            extraKeyboardOption = i;
            preferences.edit().putInt("extra_keyboard", i).apply();
            showAdvanced();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (popup != null && popup.isOpen()) {
            popup.hidePopup();
            return;
        }
        super.onBackPressed();
    }

    /** "Saved: A, B" from the save files, or a hint when there are none. */
    private String savedCharacters() {
        File dir = new File(getExternalFilesDir(null), "saves");
        File[] files = dir.listFiles((d, name) -> name.endsWith(".cs"));
        if (files == null || files.length == 0)
            return "No saved characters yet: Play to start one";
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        StringBuilder sb = new StringBuilder("Saved: ");
        for (int i = 0; i < files.length; i++) {
            if (i > 0)
                sb.append(", ");
            String n = files[i].getName();
            sb.append(n.substring(0, n.length() - 3));
        }
        return sb.toString();
    }

    private LinearLayout.LayoutParams fullWidth(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, top, 0, 0);
        return lp;
    }

    private TextView button(String label, DCSSTheme.Kind kind, int sp) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(DCSSTheme.textColor(kind));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        DCSSTheme.font(b, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(54));
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        b.setBackground(DCSSTheme.stateful(this, kind));
        b.setClickable(true);
        b.setHapticFeedbackEnabled(true);
        return b;
    }

    private View heading(String text) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4), dp(22), dp(4), dp(8));
        TextView h = new TextView(this);
        h.setText(text);
        h.setTextColor(DCSSTheme.TITLE);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        DCSSTheme.font(h, true);
        h.setLetterSpacing(0.05f);
        h.setPadding(0, 0, 0, dp(4));
        box.addView(h);
        View line = new View(this);
        line.setBackgroundColor(Color.argb(140, 139, 109, 63));
        box.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        LinearLayout.LayoutParams lp = fullWidth(0);
        box.setLayoutParams(lp);
        return box;
    }

    /** A settings row: name on the left, something on the right. */
    private LinearLayout row(LinearLayout col, String name) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(56));
        r.setPadding(dp(16), dp(6), dp(14), dp(6));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor("#1e1b17"));
        g.setCornerRadius(dp(10));
        g.setStroke(Math.max(1, dp(1)), Color.parseColor("#4a3e2c"));
        r.setBackground(DCSSTheme.stateful(this, g));
        r.setClickable(true);
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextColor(DCSSTheme.TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        DCSSTheme.font(t, false);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(r, fullWidth(dp(6)));
        return r;
    }

    private TextView valueRow(LinearLayout col, String name, String value,
                              View.OnClickListener click) {
        LinearLayout r = row(col, name);
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(DCSSTheme.TITLE);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        DCSSTheme.font(v, true);
        v.setCompoundDrawablePadding(dp(8));
        r.addView(v);
        TextView arrow = new TextView(this);
        arrow.setText(" \u25BE");
        arrow.setTextColor(DCSSTheme.TITLE);
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        r.addView(arrow);
        r.setOnClickListener(x -> {
            x.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            click.onClick(x);
        });
        return v;
    }

    private interface Toggle { void set(boolean on); }

    private View switchRow(LinearLayout col, String name, boolean on, Toggle toggle) {
        LinearLayout r = row(col, name);
        GoldSwitch s = new GoldSwitch(this, on);
        r.addView(s, new LinearLayout.LayoutParams(dp(56), dp(30)));
        r.setOnClickListener(x -> {
            x.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            s.setOn(!s.on);
            toggle.set(s.on);
        });
        return s;
    }

    /** An on / off switch in the theme: gold when on, stone when off. */
    private static class GoldSwitch extends View {
        boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        GoldSwitch(Context c, boolean on) {
            super(c);
            this.on = on;
            setContentDescription(on ? "on" : "off");
        }

        void setOn(boolean on) {
            this.on = on;
            setContentDescription(on ? "on" : "off");
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth(), h = getHeight(), st = Math.max(1f, 1.5f * d);
            r.set(st, st, w - st, h - st);
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? Color.parseColor("#4f3c1a") : Color.parseColor("#2b2621"));
            c.drawRoundRect(r, h / 2, h / 2, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(st);
            p.setColor(on ? Color.parseColor("#d0a95c") : Color.parseColor("#5e5240"));
            c.drawRoundRect(r, h / 2, h / 2, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? Color.parseColor("#ffe7ad") : Color.parseColor("#968c7d"));
            float rad = h / 2 - 4 * d;
            c.drawCircle(on ? w - h / 2 : h / 2, h / 2, rad, p);
        }
    }

    // Start game
    private void startGame(View v) {
        Intent intent = new Intent(getBaseContext(), DungeonCrawlStoneSoup.class);
        intent.putExtra("keyboard", keyboardOption);
        intent.putExtra("extra_keyboard", extraKeyboardOption);
        intent.putExtra("keyboard_size", Math.round(keyboardSizePx));
        intent.putExtra("full_screen", fullScreen);
        intent.putExtra("vibrate_danger", vibrateDanger);
        intent.putExtra("menu_size_percent", MENU_SIZE_PERCENT[menuSizeOption]);
        intent.putExtra("row_pad_dp", ROW_PAD_DP[rowSpacingOption]);
        startActivity(intent);
    }

    // Reset the init file
    private void resetInitFile(boolean force) {
        if (!initFile.exists() || force) {
            try {
                FileWriter writer = new FileWriter(initFile);
                writer.close();
            } catch (IOException e) {
                Log.e(TAG, "Can't write init file: " + e.getMessage());
            }
        }
    }

    // Edit init file
    private void editInitFile(View v) {
        Intent intent = new Intent(getBaseContext(), DCSSTextEditor.class);
        intent.putExtra("file", initFile);
        startActivity(intent);
    }

    // Open morgue
    private void openMorgue(View v) {
        Intent intent = new Intent(getBaseContext(), DCSSMorgue.class);
        startActivity(intent);
    }

    // Open mods
    private void openMods(View v) {
        Intent intent = new Intent(getBaseContext(), DCSSMods.class);
        startActivity(intent);
    }
}
