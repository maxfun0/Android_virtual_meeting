package com.example.vcam;

import android.app.Activity;
import android.content.res.Configuration;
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
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Resilient, draggable, zero-permission in-app floating HUD attached to the foreground
 * Activity's DecorView.
 *
 * Behavior:
 * - Appears when virtual video / mic injection starts.
 * - Stays visible when the user closes video in the meeting (switches to paused/standby
 *   status with remaining/total duration and a manual "×" dismiss button).
 * - Hides only when the user explicitly taps "×" (reappears automatically next time video starts).
 * - Tracks the live resumed Activity stack and keeps normalized drag coordinates within bounds.
 */
public class PlaybackOverlay {

    private static final String OVERLAY_TAG = "vcam_playback_hud_pill";
    private static final long TICK_MS = 500L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean hooksInstalled = new AtomicBoolean(false);

    private static final Object STACK_LOCK = new Object();
    private static final List<WeakReference<Activity>> resumedStack = new ArrayList<>();

    private static volatile boolean active = false;
    private static volatile boolean keepVisible = false;
    private static volatile boolean userDismissed = false;
    private static volatile boolean pinnedDisabled = false;

    private static volatile WeakReference<Activity> currentActivityRef = null;
    private static volatile WeakReference<LinearLayout> hudRootRef = null;
    private static volatile WeakReference<TextView> statusViewRef = null;
    private static volatile WeakReference<TextView> rotateBtnRef = null;
    private static volatile WeakReference<TextView> toggleBtnRef = null;
    private static volatile WeakReference<TextView> closeBtnRef = null;
    private static volatile WeakReference<View> watchedDecorRef = null;

    // Cache last rendered text/style signature to avoid unnecessary layout churn
    private static String lastRenderedText = "";
    private static int lastRenderedMode = -1; // 0=disabled, 1=completed, 2=live, 3=paused
    private static int lastRotateBtnState = -1; // -1=gone, 0=off, 1=on

    // Normalized position in [0, 1] relative to draggable area; <0 means default top-left
    private static volatile float savedFracX = -1f;
    private static volatile float savedFracY = -1f;
    private static volatile boolean isDraggingNow = false;

    private static final View.OnLayoutChangeListener decorLayoutListener =
            (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                    MAIN.post(PlaybackOverlay::reclampCurrentPill);
                }
            };

    private static final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!shouldStayVisible()) {
                hideOnMainThread();
                return;
            }
            if (!active && !pinnedDisabled && isAnyInjectionActive()) {
                active = true;
            }
            updateUiOnMainThread();
            if (shouldStayVisible()) {
                MAIN.postDelayed(this, TICK_MS);
            }
        }
    };

    private static boolean isAnyInjectionActive() {
        return !VcamConfig.isDisabled()
                && (HookMain.hasActiveVirtualVideo() || AudioInjector.isRunning());
    }

    public static boolean shouldStayVisible() {
        return !userDismissed && (keepVisible || active || pinnedDisabled);
    }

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
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onPause", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        removeFromResumedStack((Activity) param.thisObject);
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onDestroy", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        removeFromResumedStack((Activity) param.thisObject);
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

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onConfigurationChanged",
                    Configuration.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (shouldStayVisible()) {
                        MAIN.postDelayed(PlaybackOverlay::reclampCurrentPill, 120L);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void pushToResumedStack(Activity act) {
        if (act == null) return;
        synchronized (STACK_LOCK) {
            Iterator<WeakReference<Activity>> it = resumedStack.iterator();
            while (it.hasNext()) {
                Activity cur = it.next().get();
                if (cur == null || cur == act || cur.isFinishing() || cur.isDestroyed()) {
                    it.remove();
                }
            }
            resumedStack.add(new WeakReference<>(act));
        }
    }

    private static void removeFromResumedStack(Activity act) {
        if (act == null) return;
        synchronized (STACK_LOCK) {
            Iterator<WeakReference<Activity>> it = resumedStack.iterator();
            while (it.hasNext()) {
                Activity cur = it.next().get();
                if (cur == null || cur == act || cur.isFinishing() || cur.isDestroyed()) {
                    it.remove();
                }
            }
        }
    }

    public static boolean isPinnedDisabled() {
        return pinnedDisabled;
    }

    private static void onActivityResumed(Activity activity) {
        if (activity == null) return;
        pushToResumedStack(activity);
        currentActivityRef = new WeakReference<>(activity);
        if (!userDismissed && !active && !pinnedDisabled && isAnyInjectionActive()) {
            active = true;
            keepVisible = true;
        }
        if (shouldStayVisible()) {
            MAIN.post(() -> {
                updateUiOnMainThread();
                MAIN.removeCallbacks(ticker);
                if (shouldStayVisible()) {
                    MAIN.postDelayed(ticker, TICK_MS);
                }
            });
        }
    }

    /** Fast-path self-healing check called during active playback loops. */
    public static void ensureVisibleIfActive() {
        if (!active && !pinnedDisabled && !VcamConfig.isDisabled()) {
            onVideoStarted();
        }
    }

    public static void onVideoStarted() {
        if (VcamConfig.isDisabled()) return;
        userDismissed = false;
        pinnedDisabled = false;
        active = true;
        keepVisible = true;
        MAIN.removeCallbacks(ticker);
        MAIN.post(() -> {
            updateUiOnMainThread();
            if (shouldStayVisible()) {
                MAIN.postDelayed(ticker, TICK_MS);
            }
        });
    }

    public static void onPlaybackCompleted() {
        if (!shouldStayVisible()) return;
        MAIN.post(PlaybackOverlay::updateUiOnMainThread);
    }

    public static void onExternalReenabled() {
        pinnedDisabled = false;
        if (!userDismissed && keepVisible) {
            active = isAnyInjectionActive();
            MAIN.removeCallbacks(ticker);
            MAIN.post(() -> {
                updateUiOnMainThread();
                if (shouldStayVisible()) {
                    MAIN.postDelayed(ticker, TICK_MS);
                }
            });
        }
    }

    public static void onVideoStopped() {
        active = false;
        // Keep the floating pill visible in paused/standby mode when video is closed,
        // unless the user explicitly dismissed it via "×".
        if (userDismissed) {
            MAIN.removeCallbacks(ticker);
            MAIN.post(PlaybackOverlay::hideOnMainThread);
            return;
        }
        if (keepVisible || pinnedDisabled) {
            MAIN.removeCallbacks(ticker);
            MAIN.post(() -> {
                updateUiOnMainThread();
                if (shouldStayVisible()) {
                    MAIN.postDelayed(ticker, TICK_MS);
                }
            });
        }
    }

    public static void dismissCompletely() {
        userDismissed = true;
        keepVisible = false;
        active = false;
        pinnedDisabled = false;
        MAIN.removeCallbacks(ticker);
        MAIN.post(PlaybackOverlay::hideOnMainThread);
    }

    private static void onToggleRotateClicked() {
        boolean next = !VcamConfig.isPreviewRotate();
        VcamConfig.setPreviewRotateFromOverlay(next);
        updateUiOnMainThread();
    }

    private static void onToggleDisableClicked() {
        boolean nowDisabled = !VcamConfig.isDisabled();
        userDismissed = false;
        keepVisible = true;
        if (nowDisabled) {
            pinnedDisabled = true;
            active = false;
            VcamConfig.setDisabledFromOverlay(true);
        } else {
            pinnedDisabled = false;
            VcamConfig.setDisabledFromOverlay(false);
            active = isAnyInjectionActive();
        }
        MAIN.removeCallbacks(ticker);
        updateUiOnMainThread();
        if (shouldStayVisible()) {
            MAIN.postDelayed(ticker, TICK_MS);
        }
    }

    private static void updateUiOnMainThread() {
        if (!shouldStayVisible()) {
            hideOnMainThread();
            return;
        }
        boolean isDisabled = VcamConfig.isDisabled();
        Activity a = resolveForegroundActivity();
        if (a == null) return;
        LinearLayout root = ensureAttached(a);
        if (root == null) return;

        TextView statusTv = statusViewRef != null ? statusViewRef.get() : null;
        TextView rotateBtn = rotateBtnRef != null ? rotateBtnRef.get() : null;
        TextView toggleBtn = toggleBtnRef != null ? toggleBtnRef.get() : null;
        TextView closeBtn = closeBtnRef != null ? closeBtnRef.get() : null;
        if (statusTv == null || rotateBtn == null || toggleBtn == null || closeBtn == null) return;

        String label;
        int mode; // 0=disabled, 1=completed, 2=live, 3=paused
        int textColor;
        int rotState = -1; // -1=gone, 0=off, 1=on
        boolean showClose;

        if (isDisabled) {
            mode = 0;
            label = "⏸ 已临时关闭";
            textColor = Color.parseColor("#CBD5E1");
            rotState = -1;
            showClose = true;
        } else {
            long totalMs = MediaSyncClock.getDurationUs() / 1000L;
            boolean completed = MediaSyncClock.isPlaybackCompleted();
            boolean live = isAnyInjectionActive();
            long remMs = completed ? 0L : (MediaSyncClock.getRemainingUs() / 1000L);
            if (totalMs > 0L && remMs > totalMs) remMs = totalMs;

            if (completed) {
                mode = 1;
                label = "■ 已播完 00:00/" + formatDuration(totalMs);
                textColor = Color.parseColor("#FDE68A");
                showClose = true;
            } else if (live) {
                mode = 2;
                label = (totalMs > 0L)
                        ? ("● 剩 " + formatDuration(remMs) + " / 总 " + formatDuration(totalMs))
                        : "● 正在播放";
                textColor = Color.WHITE;
                showClose = false;
            } else {
                mode = 3;
                if (totalMs > 0L && VcamConfig.isResumeProgress()) {
                    label = "⏸ 剩 " + formatDuration(remMs) + " / 总 " + formatDuration(totalMs);
                } else if (totalMs > 0L) {
                    label = "⏸ 已关视频 / 总 " + formatDuration(totalMs);
                } else {
                    label = "⏸ 已关视频";
                }
                textColor = Color.parseColor("#CBD5E1");
                showClose = true;
            }

            if (VcamConfig.isSensorLand()) {
                rotState = VcamConfig.isPreviewRotate() ? 1 : 0;
            }
        }

        if (!label.equals(lastRenderedText)) {
            statusTv.setText(label);
            lastRenderedText = label;
        }
        if (mode != lastRenderedMode) {
            statusTv.setTextColor(textColor);
            if (mode == 0) {
                toggleBtn.setText("恢复");
                toggleBtn.setTextColor(Color.parseColor("#86EFAC"));
                styleActionBadge(a, toggleBtn, "#4422C55E", "#7786EFAC");
            } else {
                toggleBtn.setText("临时关闭");
                toggleBtn.setTextColor(Color.parseColor("#FCA5A5"));
                styleActionBadge(a, toggleBtn, "#44EF4444", "#77FCA5A5");
            }
            closeBtn.setVisibility(showClose ? View.VISIBLE : View.GONE);
            lastRenderedMode = mode;
        }
        if (rotState != lastRotateBtnState) {
            if (rotState < 0) {
                rotateBtn.setVisibility(View.GONE);
            } else {
                boolean rotOn = (rotState == 1);
                rotateBtn.setVisibility(View.VISIBLE);
                rotateBtn.setText(rotOn ? "↻开" : "↻关");
                rotateBtn.setTextColor(Color.parseColor(rotOn ? "#93C5FD" : "#CBD5E1"));
                styleActionBadge(a, rotateBtn, rotOn ? "#443B82F6" : "#3364748B",
                        rotOn ? "#7793C5FD" : "#55CBD5E1");
            }
            lastRotateBtnState = rotState;
        }

        root.setVisibility(View.VISIBLE);
        root.setAlpha(1f);
        if (root.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) root.getParent();
            if (parent.getChildCount() > 0 && parent.getChildAt(parent.getChildCount() - 1) != root) {
                root.bringToFront();
            }
        }
        reclampCurrentPill();
    }

    private static void reclampCurrentPill() {
        if (isDraggingNow) return;
        LinearLayout pill = hudRootRef != null ? hudRootRef.get() : null;
        if (pill == null || !(pill.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) pill.getParent();
        int pw = parent.getWidth();
        int ph = parent.getHeight();
        int bw = pill.getWidth();
        int bh = pill.getHeight();
        if (pw <= 0 || ph <= 0 || bw <= 0 || bh <= 0) return;

        Activity a = resolveForegroundActivity();
        int minTop = a != null ? getStatusBarHeight(a) : 0;
        int maxX = Math.max(0, pw - bw);
        int maxY = Math.max(minTop, ph - bh);

        if (savedFracX >= 0f && savedFracY >= 0f) {
            float targetX = savedFracX * maxX;
            float targetY = minTop + savedFracY * Math.max(0, maxY - minTop);
            pill.setX(Math.max(0f, Math.min(targetX, maxX)));
            pill.setY(Math.max(minTop, Math.min(targetY, maxY)));
        } else {
            float curX = pill.getX();
            float curY = pill.getY();
            if (curX < 0f || curX > maxX) {
                pill.setX(Math.max(0f, Math.min(curX, maxX)));
            }
            if (curY < minTop || curY > maxY) {
                pill.setY(Math.max(minTop, Math.min(curY, maxY)));
            }
        }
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
            if (existing != null && existing.getParent() == root && existing.isAttachedToWindow()) {
                return existing;
            }
            if (existing != null && existing.getParent() instanceof ViewGroup) {
                ((ViewGroup) existing.getParent()).removeView(existing);
            }
            View oldDecor = watchedDecorRef != null ? watchedDecorRef.get() : null;
            if (oldDecor != null && oldDecor != root) {
                try { oldDecor.removeOnLayoutChangeListener(decorLayoutListener); } catch (Throwable ignored) {}
            }
            View byTag = root.findViewWithTag(OVERLAY_TAG);
            if (byTag instanceof ViewGroup) {
                root.removeView(byTag);
            }

            // Reset render caches since we are creating fresh child TextViews
            lastRenderedText = "";
            lastRenderedMode = -1;
            lastRotateBtnState = -1;

            LinearLayout pill = createPillLayout(a, root);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.topMargin = getStatusBarHeight(a) + dp(a, 10);
            lp.leftMargin = dp(a, 12);
            root.addView(pill, lp);
            root.addOnLayoutChangeListener(decorLayoutListener);
            watchedDecorRef = new WeakReference<>(root);

            pill.post(PlaybackOverlay::reclampCurrentPill);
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
        box.setElevation(dp(a, 48));
        box.setTranslationZ(dp(a, 48));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(a, 18));
        bg.setColor(Color.parseColor("#D90F172A"));
        bg.setStroke(dp(a, 1), Color.parseColor("#66FFFFFF"));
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

        TextView rotateBtn = new TextView(a);
        rotateBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        rotateBtn.setTypeface(Typeface.DEFAULT_BOLD);
        rotateBtn.setSingleLine(true);
        LinearLayout.LayoutParams rotLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rotLp.rightMargin = dp(a, 5);
        rotateBtn.setPadding(dp(a, 7), dp(a, 3), dp(a, 7), dp(a, 3));
        rotateBtn.setVisibility(View.GONE);
        rotateBtn.setOnClickListener(v -> onToggleRotateClicked());
        box.addView(rotateBtn, rotLp);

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
                            isDraggingNow = true;
                        }
                    }
                    if (dragging[0]) {
                        float newX = event.getRawX() + dX[0];
                        float newY = event.getRawY() + dY[0];
                        int pw = parent.getWidth();
                        int ph = parent.getHeight();
                        int maxX = Math.max(0, pw - box.getWidth());
                        int maxY = Math.max(minTop, ph - box.getHeight());
                        newX = Math.max(0f, Math.min(newX, maxX));
                        newY = Math.max(minTop, Math.min(newY, maxY));
                        box.setX(newX);
                        box.setY(newY);
                        savedFracX = maxX > 0 ? (newX / maxX) : 0f;
                        int rangeY = Math.max(1, maxY - minTop);
                        savedFracY = Math.max(0f, Math.min(1f, (newY - minTop) / rangeY));
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging[0] = false;
                    isDraggingNow = false;
                    return true;
                default:
                    return false;
            }
        };
        box.setOnTouchListener(dragListener);
        statusTv.setOnTouchListener(dragListener);

        statusViewRef = new WeakReference<>(statusTv);
        rotateBtnRef = new WeakReference<>(rotateBtn);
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
        View oldDecor = watchedDecorRef != null ? watchedDecorRef.get() : null;
        watchedDecorRef = null;
        if (oldDecor != null) {
            try { oldDecor.removeOnLayoutChangeListener(decorLayoutListener); } catch (Throwable ignored) {}
        }
        LinearLayout root = hudRootRef != null ? hudRootRef.get() : null;
        hudRootRef = null;
        statusViewRef = null;
        rotateBtnRef = null;
        toggleBtnRef = null;
        closeBtnRef = null;
        lastRenderedText = "";
        lastRenderedMode = -1;
        lastRotateBtnState = -1;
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
        synchronized (STACK_LOCK) {
            for (int i = resumedStack.size() - 1; i >= 0; i--) {
                Activity a = resumedStack.get(i).get();
                if (a != null && !a.isFinishing() && !a.isDestroyed() && a.getWindow() != null) {
                    return a;
                }
            }
        }
        Activity fallback = null;
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = XposedHelpers.callStaticMethod(atCls, "currentActivityThread");
            if (at != null) {
                Field fActivities = atCls.getDeclaredField("mActivities");
                fActivities.setAccessible(true);
                Object mapObj = fActivities.get(at);
                if (mapObj instanceof Map) {
                    Map<?, ?> activities = (Map<?, ?>) mapObj;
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
                }
            }
        } catch (Throwable ignored) {}
        Activity cached = currentActivityRef != null ? currentActivityRef.get() : null;
        if (cached != null && !cached.isFinishing() && !cached.isDestroyed()) {
            return cached;
        }
        return fallback;
    }
}
