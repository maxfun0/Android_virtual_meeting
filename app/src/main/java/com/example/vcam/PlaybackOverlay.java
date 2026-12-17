package com.example.vcam;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Draggable, zero-permission in-app floating HUD attached to the foreground Activity's DecorView.
 * Displays virtual video remaining/total duration and provides a one-tap button to
 * temporarily disable ("临时关闭") or restore ("恢复") the module without leaving the meeting.
 */
public class PlaybackOverlay {

    private static final String OVERLAY_TAG = "vcam_playback_hud_pill";
    private static final long TICK_MS = 500L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean hooksInstalled = new AtomicBoolean(false);

    private static volatile boolean active = false;
    private static volatile boolean pinnedDisabled = false;
    private static volatile WeakReference<Activity> currentActivityRef = null;
    private static volatile WeakReference<LinearLayout> hudRootRef = null;
    private static volatile WeakReference<TextView> statusViewRef = null;
    private static volatile WeakReference<TextView> toggleBtnRef = null;
    private static volatile WeakReference<TextView> closeBtnRef = null;

    // Remember user-dragged coordinates across Activity switches
    private static volatile float savedX = -1f;
    private static volatile float savedY = -1f;

    private static final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!active && !pinnedDisabled) {
                hideOnMainThread();
                return;
            }
            if (!pinnedDisabled && VcamConfig.isDisabled()) {
                active = false;
                hideOnMainThread();
                return;
            }
            updateUiOnMainThread();
            if (active || pinnedDisabled) {
                MAIN.postDelayed(this, TICK_MS);
            }
        }
    };

    public static void installHooks(ClassLoader cl) {
        if (!hooksInstalled.compareAndSet(false, true)) return;

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        onActivityResumed((Activity) param.thisObject);
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onWindowFocusChanged",
                    boolean.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.args[0]) && param.thisObject instanceof Activity) {
                        onActivityResumed((Activity) param.thisObject);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    public static boolean isPinnedDisabled() {
        return pinnedDisabled;
    }

    private static void onActivityResumed(Activity activity) {
        if (activity == null) return;
        currentActivityRef = new WeakReference<>(activity);
        if (active || pinnedDisabled) {
            MAIN.post(PlaybackOverlay::updateUiOnMainThread);
        }
    }

    public static void onVideoStarted() {
        if (VcamConfig.isDisabled()) return;
        pinnedDisabled = false;
        active = true;
        MAIN.removeCallbacks(ticker);
        MAIN.post(() -> {
            updateUiOnMainThread();
            if (active || pinnedDisabled) {
                MAIN.postDelayed(ticker, TICK_MS);
            }
        });
    }

    public static void onPlaybackCompleted() {
        if (!active) return;
        MAIN.post(PlaybackOverlay::updateUiOnMainThread);
    }

    public static void onExternalReenabled() {
        if (pinnedDisabled) {
            pinnedDisabled = false;
            MAIN.post(PlaybackOverlay::updateUiOnMainThread);
        }
    }

    public static void onVideoStopped() {
        active = false;
        if (pinnedDisabled) {
            // Keep compact disabled pill on screen so user can one-tap restore
            MAIN.post(PlaybackOverlay::updateUiOnMainThread);
            return;
        }
        MAIN.removeCallbacks(ticker);
        MAIN.post(PlaybackOverlay::hideOnMainThread);
    }

    public static void dismissCompletely() {
        active = false;
        pinnedDisabled = false;
        MAIN.removeCallbacks(ticker);
        MAIN.post(PlaybackOverlay::hideOnMainThread);
    }

    private static void onToggleDisableClicked() {
        boolean nowDisabled = !VcamConfig.isDisabled();
        if (nowDisabled) {
            pinnedDisabled = true;
            active = false;
            VcamConfig.setDisabledFromOverlay(true);
            MAIN.removeCallbacks(ticker);
            updateUiOnMainThread();
            MAIN.postDelayed(ticker, TICK_MS);
        } else {
            pinnedDisabled = false;
            active = true;
            VcamConfig.setDisabledFromOverlay(false);
            MAIN.removeCallbacks(ticker);
            updateUiOnMainThread();
            MAIN.postDelayed(ticker, TICK_MS);
        }
    }

    private static void updateUiOnMainThread() {
        if (!active && !pinnedDisabled) {
            hideOnMainThread();
            return;
        }
        boolean isDisabled = VcamConfig.isDisabled();
        if (isDisabled && !pinnedDisabled) {
            active = false;
            hideOnMainThread();
            return;
        }

        Activity a = resolveForegroundActivity();
        if (a == null) return;
        LinearLayout root = ensureAttached(a);
        if (root == null) return;

        TextView statusTv = statusViewRef != null ? statusViewRef.get() : null;
        TextView toggleBtn = toggleBtnRef != null ? toggleBtnRef.get() : null;
        TextView closeBtn = closeBtnRef != null ? closeBtnRef.get() : null;
        if (statusTv == null || toggleBtn == null || closeBtn == null) return;

        if (isDisabled) {
            statusTv.setText("⏸ 已临时关闭");
            statusTv.setTextColor(Color.parseColor("#CBD5E1"));
            toggleBtn.setText("恢复");
            toggleBtn.setTextColor(Color.parseColor("#86EFAC"));
            styleActionBadge(a, toggleBtn, "#4422C55E", "#7786EFAC");
            closeBtn.setVisibility(View.VISIBLE);
        } else {
            long totalMs = MediaSyncClock.getDurationUs() / 1000L;
            boolean completed = MediaSyncClock.isPlaybackCompleted();
            long remMs = completed ? 0L : (MediaSyncClock.getRemainingUs() / 1000L);
            if (totalMs > 0L && remMs > totalMs) remMs = totalMs;

            String label;
            if (completed) {
                label = "■ 已播完 00:00/" + formatDuration(totalMs);
                statusTv.setTextColor(Color.parseColor("#FDE68A"));
            } else if (totalMs > 0L) {
                label = "● 剩 " + formatDuration(remMs) + " / 总 " + formatDuration(totalMs);
                statusTv.setTextColor(Color.WHITE);
            } else {
                label = "● 视频播放中";
                statusTv.setTextColor(Color.WHITE);
            }
            statusTv.setText(label);
            toggleBtn.setText("临时关闭");
            toggleBtn.setTextColor(Color.parseColor("#FCA5A5"));
            styleActionBadge(a, toggleBtn, "#44EF4444", "#77FCA5A5");
            closeBtn.setVisibility(View.GONE);
        }

        root.setVisibility(View.VISIBLE);
        root.bringToFront();
    }

    private static LinearLayout ensureAttached(Activity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return null;
        try {
            Window w = a.getWindow();
            if (w == null) return null;
            View decor = w.getDecorView();
            if (!(decor instanceof FrameLayout)) return null;
            FrameLayout root = (FrameLayout) decor;

            LinearLayout existing = hudRootRef != null ? hudRootRef.get() : null;
            if (existing != null && existing.getParent() == root) {
                return existing;
            }
            if (existing != null && existing.getParent() instanceof ViewGroup) {
                ((ViewGroup) existing.getParent()).removeView(existing);
            }
            View byTag = root.findViewWithTag(OVERLAY_TAG);
            if (byTag instanceof ViewGroup) {
                root.removeView(byTag);
            }

            LinearLayout pill = createPillLayout(a, root);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.topMargin = getStatusBarHeight(a) + dp(a, 10);
            lp.leftMargin = dp(a, 12);
            root.addView(pill, lp);

            if (savedX >= 0f && savedY >= 0f) {
                pill.setX(savedX);
                pill.setY(savedY);
            }
            hudRootRef = new WeakReference<>(pill);
            return pill;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static LinearLayout createPillLayout(Activity a, FrameLayout parent) {
        LinearLayout box = new LinearLayout(a);
        box.setTag(OVERLAY_TAG);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(a, 10), dp(a, 5), dp(a, 6), dp(a, 5));
        box.setElevation(dp(a, 6));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(a, 18));
        bg.setColor(Color.parseColor("#D40F172A"));
        bg.setStroke(dp(a, 1), Color.parseColor("#55FFFFFF"));
        box.setBackground(bg);

        TextView statusTv = new TextView(a);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        statusTv.setTextColor(Color.WHITE);
        statusTv.setSingleLine(true);
        box.addView(statusTv);

        View divider = new View(a);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(a, 1), dp(a, 14));
        divLp.leftMargin = dp(a, 8);
        divLp.rightMargin = dp(a, 6);
        divider.setBackgroundColor(Color.parseColor("#44FFFFFF"));
        box.addView(divider, divLp);

        TextView toggleBtn = new TextView(a);
        toggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        toggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        toggleBtn.setSingleLine(true);
        toggleBtn.setPadding(dp(a, 8), dp(a, 3), dp(a, 8), dp(a, 3));
        toggleBtn.setOnClickListener(v -> onToggleDisableClicked());
        box.addView(toggleBtn);

        TextView closeBtn = new TextView(a);
        closeBtn.setText("×");
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        closeBtn.setTextColor(Color.parseColor("#94A3B8"));
        closeBtn.setPadding(dp(a, 6), dp(a, 1), dp(a, 5), dp(a, 1));
        closeBtn.setVisibility(View.GONE);
        closeBtn.setOnClickListener(v -> dismissCompletely());
        box.addView(closeBtn);

        // Drag support on container & status text without interfering with button taps
        final float touchSlop = ViewConfiguration.get(a).getScaledTouchSlop();
        final float[] downRawX = new float[1];
        final float[] downRawY = new float[1];
        final float[] dX = new float[1];
        final float[] dY = new float[1];
        final boolean[] dragging = new boolean[1];
        final int minTop = getStatusBarHeight(a);

        View.OnTouchListener dragListener = (v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX[0] = event.getRawX();
                    downRawY[0] = event.getRawY();
                    dX[0] = box.getX() - downRawX[0];
                    dY[0] = box.getY() - downRawY[0];
                    dragging[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging[0]) {
                        float mx = event.getRawX() - downRawX[0];
                        float my = event.getRawY() - downRawY[0];
                        if (Math.hypot(mx, my) > touchSlop) {
                            dragging[0] = true;
                        }
                    }
                    if (dragging[0]) {
                        float newX = event.getRawX() + dX[0];
                        float newY = event.getRawY() + dY[0];
                        int pw = parent.getWidth();
                        int ph = parent.getHeight();
                        if (pw > box.getWidth()) {
                            newX = Math.max(0f, Math.min(newX, pw - box.getWidth()));
                        }
                        if (ph > box.getHeight()) {
                            newY = Math.max(minTop, Math.min(newY, ph - box.getHeight()));
                        }
                        box.setX(newX);
                        box.setY(newY);
                        savedX = newX;
                        savedY = newY;
                    }
                    return true;
                default:
                    return false;
            }
        };
        box.setOnTouchListener(dragListener);
        statusTv.setOnTouchListener(dragListener);

        statusViewRef = new WeakReference<>(statusTv);
        toggleBtnRef = new WeakReference<>(toggleBtn);
        closeBtnRef = new WeakReference<>(closeBtn);
        return box;
    }

    private static void styleActionBadge(Activity a, TextView tv, String fillHex, String strokeHex) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(dp(a, 12));
        gd.setColor(Color.parseColor(fillHex));
        gd.setStroke(dp(a, 1), Color.parseColor(strokeHex));
        tv.setBackground(gd);
    }

    private static void hideOnMainThread() {
        LinearLayout root = hudRootRef != null ? hudRootRef.get() : null;
        hudRootRef = null;
        statusViewRef = null;
        toggleBtnRef = null;
        closeBtnRef = null;
        if (root != null) {
            try {
                if (root.getParent() instanceof ViewGroup) {
                    ((ViewGroup) root.getParent()).removeView(root);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static int dp(Activity a, int value) {
        DisplayMetrics dm = a.getResources().getDisplayMetrics();
        return Math.round(value * dm.density);
    }

    private static int getStatusBarHeight(Activity a) {
        try {
            int resId = a.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                return a.getResources().getDimensionPixelSize(resId);
            }
        } catch (Throwable ignored) {}
        return dp(a, 28);
    }

    private static String formatDuration(long ms) {
        if (ms < 0L) ms = 0L;
        long totalSec = (ms + 500L) / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static Activity resolveForegroundActivity() {
        Activity a = currentActivityRef != null ? currentActivityRef.get() : null;
        if (a != null && !a.isFinishing() && !a.isDestroyed()) {
            return a;
        }
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = XposedHelpers.callStaticMethod(atCls, "currentActivityThread");
            if (at == null) return null;
            Field fActivities = atCls.getDeclaredField("mActivities");
            fActivities.setAccessible(true);
            Object mapObj = fActivities.get(at);
            if (!(mapObj instanceof Map)) return null;
            Map<?, ?> activities = (Map<?, ?>) mapObj;
            Activity fallback = null;
            for (Object rec : activities.values()) {
                if (rec == null) continue;
                Class<?> recCls = rec.getClass();
                Field fAct = recCls.getDeclaredField("activity");
                fAct.setAccessible(true);
                Activity act = (Activity) fAct.get(rec);
                if (act == null || act.isFinishing() || act.isDestroyed()) continue;
                fallback = act;
                Field fPaused = recCls.getDeclaredField("paused");
                fPaused.setAccessible(true);
                if (!fPaused.getBoolean(rec)) {
                    currentActivityRef = new WeakReference<>(act);
                    return act;
                }
            }
            if (fallback != null) {
                currentActivityRef = new WeakReference<>(fallback);
                return fallback;
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
