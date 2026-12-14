package org.develz.crawl;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.TextView;

/*
 * Touch UI: the CONTINUE bar shown while the game waits at a "--more--"
 * pause (touch-mapping/08-more-and-pauses.txt, decisions P1-P4).
 *
 *  - Fills in from left to right for READY_DELAY_MS; taps are ignored until
 *    it is full, so a player tapping fast cannot skip a warning unread.
 *  - A touch only counts if the finger went DOWN after the bar was ready.
 *  - Forced (danger) pauses can vibrate the phone.
 */
public class DCSSContinueBar extends TextView {

    public interface Listener {
        void onContinue();
    }

    private static final long READY_DELAY_MS = 500;

    // (DCSSTheme: stone, filling with the gold of a main choice)
    private static final int COLOR_EMPTY = Color.parseColor("#2b2621");
    private static final int COLOR_FULL = Color.parseColor("#5a451f");
    private static final int COLOR_DANGER = Color.parseColor("#8a1c1c");

    private final Paint fillPaint = new Paint();
    private final boolean vibrateOnDanger;
    private Listener listener;
    private ValueAnimator fillAnimator;
    private float fill = 0f;        // 0..1, how much of the bar is filled
    private boolean ready = false;  // full, accepts taps
    private boolean touchArmed = false;
    private boolean forced = false;

    public DCSSContinueBar(Context context, boolean vibrateOnDanger) {
        super(context);
        this.vibrateOnDanger = vibrateOnDanger;
        setText("CONTINUE");
        setGravity(Gravity.CENTER);
        setTextColor(Color.parseColor("#ffe7ad"));
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        DCSSTheme.font(this, true);
        setLetterSpacing(0.1f);
        setBackgroundColor(COLOR_EMPTY);
        setVisibility(View.GONE);
        setContentDescription("Continue");
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** True while the bar is visible and full, i.e. it would accept a tap. */
    public boolean isReady() {
        return getVisibility() == View.VISIBLE && ready;
    }

    /** Show the bar for a new pause. Must be called on the UI thread. */
    public void showBar(boolean forced) {
        this.forced = forced;
        ready = false;
        touchArmed = false;
        fill = 0f;
        setBackgroundColor(forced ? Color.parseColor("#2a0b0b") : COLOR_EMPTY);
        setVisibility(View.VISIBLE);
        bringToFront();
        if (fillAnimator != null)
            fillAnimator.cancel();
        fillAnimator = ValueAnimator.ofFloat(0f, 1f);
        fillAnimator.setDuration(READY_DELAY_MS);
        fillAnimator.setInterpolator(new LinearInterpolator());
        fillAnimator.addUpdateListener(a -> {
            fill = (float) a.getAnimatedValue();
            invalidate();
        });
        fillAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (fill >= 1f)
                    ready = true;
            }
        });
        fillAnimator.start();
        if (forced && vibrateOnDanger)
            vibrate();
    }

    /** Hide the bar. Must be called on the UI thread. */
    public void hideBar() {
        if (fillAnimator != null)
            fillAnimator.cancel();
        ready = false;
        touchArmed = false;
        setVisibility(View.GONE);
    }

    /** Continue this one pause, if the bar is ready. Returns true if it did. */
    public boolean fire() {
        if (!isReady())
            return false;
        ready = false; // one press = one continue
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null)
            listener.onContinue();
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        fillPaint.setColor(forced ? COLOR_DANGER : COLOR_FULL);
        canvas.drawRect(0, 0, getWidth() * fill, getHeight(), fillPaint);
        // the theme's bronze edge along the top
        fillPaint.setColor(forced ? COLOR_DANGER : DCSSTheme.PANEL_BORDER);
        canvas.drawRect(0, 0, getWidth(), Math.max(1f,
                getResources().getDisplayMetrics().density * 1.5f), fillPaint);
        super.onDraw(canvas);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // A finger that was already down when the bar appeared, or
                // that lands while it is still filling, does not count.
                touchArmed = ready;
                return true;
            case MotionEvent.ACTION_UP:
                boolean inside = event.getX() >= 0 && event.getX() <= getWidth()
                        && event.getY() >= 0 && event.getY() <= getHeight();
                if (touchArmed && inside)
                    fire();
                touchArmed = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                touchArmed = false;
                return true;
            default:
                return true; // swallow everything: nothing under the bar acts
        }
    }

    private void vibrate() {
        Vibrator v = (Vibrator) getContext().getSystemService(Context.VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator())
            return;
        if (Build.VERSION.SDK_INT >= 26)
            v.vibrate(VibrationEffect.createWaveform(new long[] {0, 120, 80, 120}, -1));
        else
            v.vibrate(new long[] {0, 120, 80, 120}, -1);
    }
}
