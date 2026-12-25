package io.github.luze0y.fucsuperx;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;

import java.util.function.BooleanSupplier;

/** Controls only the SettingsActivity window. Never installed in a hooked process. */
final class SettingsStatusBarController {
    private final Activity activity;
    private final BooleanSupplier modalOpen;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AccessibilityManager accessibility;
    private final Runnable tick = this::refresh;
    private final AccessibilityManager.TouchExplorationStateChangeListener explorationChanged = enabled -> interact();
    private View scrim;
    private HeaderLayout header;
    private boolean dark, resumed, focused, running, hidden, touching, keyboard, disposed;
    private boolean behaviorSaved;
    private int savedBehavior, scrollY, lastColor;
    private long startedAt, lastInteraction;

    SettingsStatusBarController(Activity activity, BooleanSupplier modalOpen) {
        this.activity = activity;
        this.modalOpen = modalOpen;
        accessibility = activity.getSystemService(AccessibilityManager.class);
    }

    void attach(FrameLayout host, HeaderLayout newHeader) {
        if (header != null) header.setOffset(0, 0);
        if (scrim != null && scrim.getParent() instanceof ViewGroup parent) parent.removeView(scrim);
        header = newHeader;
        scrim = new View(activity);
        scrim.setClickable(false);
        scrim.setFocusable(false);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setSaveEnabled(false);
        host.addView(scrim, new FrameLayout.LayoutParams(-1, 0, Gravity.TOP));
        lastColor = 0;
        scrollY = 0;
        refresh();
    }

    void setTheme(boolean dark) {
        this.dark = dark;
        refresh();
    }

    void onScroll(int y) {
        scrollY = y;
        updateBackground(SystemClock.uptimeMillis());
    }

    void onInsets(WindowInsets insets, int stableTop) {
        if (scrim != null && scrim.getLayoutParams().height != stableTop) {
            ViewGroup.LayoutParams lp = scrim.getLayoutParams();
            lp.height = stableTop;
            scrim.setLayoutParams(lp);
        }
        boolean showingKeyboard = insets.isVisible(WindowInsets.Type.ime());
        if (keyboard != showingKeyboard) {
            keyboard = showingKeyboard;
            interact();
        }
    }

    void setResumed(boolean value) {
        if (disposed || resumed == value) return;
        resumed = value;
        if (accessibility != null) {
            if (value) accessibility.addTouchExplorationStateChangeListener(explorationChanged);
            else accessibility.removeTouchExplorationStateChangeListener(explorationChanged);
        }
        if (value) focused = activity.hasWindowFocus();
        updateRunning();
    }

    void setFocused(boolean value) {
        focused = value;
        updateRunning();
    }

    private void updateRunning() {
        if (resumed && focused && !disposed) {
            if (!running) {
                running = true;
                touching = false;
                startedAt = lastInteraction = SystemClock.uptimeMillis();
                WindowInsetsController controller = activity.getWindow().getInsetsController();
                if (controller != null) {
                    savedBehavior = controller.getSystemBarsBehavior();
                    behaviorSaved = true;
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            }
            refresh();
        } else {
            running = false;
            touching = false;
            handler.removeCallbacks(tick);
            reveal();
            WindowInsetsController controller = activity.getWindow().getInsetsController();
            if (behaviorSaved && controller != null) controller.setSystemBarsBehavior(savedBehavior);
            behaviorSaved = false;
            if (header != null) header.setOffset(0, 0);
        }
    }

    void interact() {
        if (disposed) return;
        lastInteraction = SystemClock.uptimeMillis();
        if (!running) return;
        reveal();
        refresh();
    }

    void onTouch(int action) {
        if (action == MotionEvent.ACTION_DOWN) touching = true;
        else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touching = false;
        else return;
        interact();
    }

    private boolean blocked() {
        return touching || keyboard || modalOpen.getAsBoolean()
                || accessibility != null && accessibility.isTouchExplorationEnabled();
    }

    private void refresh() {
        if (disposed) return;
        long now = SystemClock.uptimeMillis();
        updateBackground(now);
        handler.removeCallbacks(tick);
        if (!running) return;
        long elapsed = Math.max(0, now - startedAt);
        if (header != null && !touching) {
            header.setOffset(SettingsStatusBarPolicy.offsetX(elapsed), SettingsStatusBarPolicy.offsetY(elapsed));
        }
        boolean blocked = blocked();
        if (SettingsStatusBarPolicy.shouldHide(now, lastInteraction, resumed, focused, blocked)) {
            WindowInsetsController controller = activity.getWindow().getInsetsController();
            if (!hidden && controller != null) {
                controller.hide(WindowInsets.Type.statusBars());
                hidden = true;
            }
        } else if (blocked) {
            reveal();
        }
        long delay = SettingsStatusBarPolicy.SHIFT_INTERVAL_MS - elapsed % SettingsStatusBarPolicy.SHIFT_INTERVAL_MS;
        long untilIdle = SettingsStatusBarPolicy.IDLE_HIDE_MS - Math.max(0, now - lastInteraction);
        if (!hidden && !blocked && untilIdle > 0) delay = Math.min(delay, untilIdle);
        handler.postDelayed(tick, delay);
    }

    private void updateBackground(long now) {
        int color = SettingsStatusBarPolicy.background(dark, scrollY, running ? now - startedAt : 0);
        if (scrim != null && color != lastColor) {
            scrim.setBackgroundColor(color);
            lastColor = color;
        }
        WindowInsetsController controller = activity.getWindow().getInsetsController();
        if (controller != null) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
            controller.setSystemBarsAppearance(SettingsStatusBarPolicy.preferDarkIcons(color) ? mask : 0, mask);
        }
    }

    private void reveal() {
        if (!hidden) return;
        WindowInsetsController controller = activity.getWindow().getInsetsController();
        if (controller != null) controller.show(WindowInsets.Type.statusBars());
        hidden = false;
    }

    void destroy() {
        setResumed(false);
        disposed = true;
        handler.removeCallbacks(tick);
        header = null;
        scrim = null;
    }

    /** Shifts app-drawn pixels only; layout, click targets and system icons stay fixed. */
    static final class HeaderLayout extends FrameLayout {
        private int offsetX, offsetY;

        HeaderLayout(Context context) { super(context); }

        void setOffset(int x, int y) {
            if (offsetX == x && offsetY == y) return;
            offsetX = x;
            offsetY = y;
            invalidate();
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            int save = canvas.save();
            canvas.translate(offsetX, offsetY);
            super.dispatchDraw(canvas);
            canvas.restoreToCount(save);
        }
    }
}
