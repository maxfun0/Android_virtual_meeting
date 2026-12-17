package com.example.vcam;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Keeps the screen awake (FLAG_KEEP_SCREEN_ON) AND holds a CPU PARTIAL_WAKE_LOCK
 * while virtual video is active, preventing both idle screen timeout and CPU sleep
 * if the user accidentally locks the screen or switches Tencent Meeting to background.
 * Also tracks foreground/screen-lock state so HookMain can distinguish accidental
 * background/lock camera closures from deliberate user camera toggles.
 */
public class ScreenKeepAwake {

    private static final int KEEP_FLAG = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
    private static final long WATCHDOG_MS = 2000L;
    private static final long WAKELOCK_TIMEOUT_MS = 4L * 60L * 60L * 1000L; // 4h safety cap

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean hooksInstalled = new AtomicBoolean(false);
    private static final Set<Integer> resumedActivities =
            Collections.synchronizedSet(new HashSet<Integer>());

    private static volatile boolean videoActive = false;
    private static volatile WeakReference<Activity> currentActivityRef = null;
    private static volatile WeakReference<Window> appliedWindowRef = null;
    private static volatile boolean hadWindowFlagBefore = false;
    private static volatile boolean hadDecorFlagBefore = false;
    private static volatile boolean appRequestedClear = false;
    private static volatile boolean clearingSelf = false;

    private static final Object WAKELOCK_SYNC = new Object();
    private static PowerManager.WakeLock partialWakeLock = null;

    private static final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!videoActive || VcamConfig.isDisabled()) {
                clearOnMainThread();
                releasePartialWakeLock();
                return;
            }
            applyOnMainThread();
            ensurePartialWakeLock();
            MAIN.postDelayed(this, WATCHDOG_MS);
        }
    };

    public static void installHooks(ClassLoader cl) {
        if (!hooksInstalled.compareAndSet(false, true)) return;

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        Activity act = (Activity) param.thisObject;
                        resumedActivities.add(System.identityHashCode(act));
                        onActivityResumed(act);
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onPause", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        resumedActivities.remove(System.identityHashCode(param.thisObject));
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onDestroy", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Activity) {
                        resumedActivities.remove(System.identityHashCode(param.thisObject));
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

        // Prevent target app from clearing FLAG_KEEP_SCREEN_ON while virtual video is playing
        try {
            XposedHelpers.findAndHookMethod("android.view.Window", cl, "clearFlags",
                    int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (clearingSelf) return;
                    int flags = (int) param.args[0];
                    if ((flags & KEEP_FLAG) != 0 && shouldProtectWindow(param.thisObject)) {
                        appRequestedClear = true;
                        param.args[0] = flags & ~KEEP_FLAG;
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod("android.view.Window", cl, "setFlags",
                    int.class, int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (clearingSelf) return;
                    int flags = (int) param.args[0];
                    int mask = (int) param.args[1];
                    if ((mask & KEEP_FLAG) != 0 && (flags & KEEP_FLAG) == 0
                            && shouldProtectWindow(param.thisObject)) {
                        appRequestedClear = true;
                        param.args[0] = flags | KEEP_FLAG;
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    /** Returns true if the target app is currently backgrounded OR the screen is off/locked. */
    public static boolean isBackgroundOrLocked(Context ctx) {
        if (resumedActivities.isEmpty()) {
            return true;
        }
        Context c = ctx != null ? ctx : VcamConfig.getContext();
        if (c != null) {
            try {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isInteractive()) {
                    return true;
                }
            } catch (Throwable ignored) {}
            try {
                KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null && km.isKeyguardLocked()) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static void onActivityResumed(Activity activity) {
        if (activity == null) return;
        currentActivityRef = new WeakReference<>(activity);
        if (videoActive && !VcamConfig.isDisabled()) {
            applyToActivity(activity);
        }
    }

    public static void onVideoStarted() {
        if (VcamConfig.isDisabled()) return;
        videoActive = true;
        ensurePartialWakeLock();
        MAIN.removeCallbacks(watchdog);
        MAIN.post(() -> {
            applyOnMainThread();
            if (videoActive && !VcamConfig.isDisabled()) {
                MAIN.postDelayed(watchdog, WATCHDOG_MS);
            }
        });
    }

    public static void onVideoStopped() {
        videoActive = false;
        MAIN.removeCallbacks(watchdog);
        releasePartialWakeLock();
        MAIN.post(ScreenKeepAwake::clearOnMainThread);
    }

    private static void ensurePartialWakeLock() {
        synchronized (WAKELOCK_SYNC) {
            try {
                if (partialWakeLock == null) {
                    Context ctx = VcamConfig.getContext();
                    if (ctx == null) return;
                    PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                    if (pm == null) return;
                    partialWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vcam:meeting_keepalive");
                    partialWakeLock.setReferenceCounted(false);
                }
                if (!partialWakeLock.isHeld()) {
                    partialWakeLock.acquire(WAKELOCK_TIMEOUT_MS);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void releasePartialWakeLock() {
        synchronized (WAKELOCK_SYNC) {
            try {
                if (partialWakeLock != null && partialWakeLock.isHeld()) {
                    partialWakeLock.release();
                }
            } catch (Throwable ignored) {}
        }
    }

    private static boolean shouldProtectWindow(Object winObj) {
        if (!videoActive || VcamConfig.isDisabled() || winObj == null) return false;
        Window applied = appliedWindowRef != null ? appliedWindowRef.get() : null;
        if (applied != null && applied == winObj) return true;
        Activity cur = currentActivityRef != null ? currentActivityRef.get() : null;
        return cur != null && cur.getWindow() == winObj;
    }

    private static void applyOnMainThread() {
        if (!videoActive || VcamConfig.isDisabled()) {
            clearOnMainThread();
            return;
        }
        Activity a = resolveForegroundActivity();
        if (a != null) {
            applyToActivity(a);
        }
    }

    private static void applyToActivity(Activity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        try {
            Window w = a.getWindow();
            if (w == null) return;

            Window prev = appliedWindowRef != null ? appliedWindowRef.get() : null;
            if (prev != null && prev != w) {
                clearWindow(prev);
            }

            if (prev != w) {
                WindowManager.LayoutParams lp = w.getAttributes();
                hadWindowFlagBefore = (lp != null && (lp.flags & KEEP_FLAG) != 0);
                View decor = w.peekDecorView();
                hadDecorFlagBefore = (decor != null && decor.getKeepScreenOn());
                appRequestedClear = false;
                appliedWindowRef = new WeakReference<>(w);
            }

            WindowManager.LayoutParams lp = w.getAttributes();
            if (lp == null || (lp.flags & KEEP_FLAG) == 0) {
                w.addFlags(KEEP_FLAG);
            }
            View decor = w.peekDecorView();
            if (decor != null && !decor.getKeepScreenOn()) {
                decor.setKeepScreenOn(true);
            }
        } catch (Throwable ignored) {}
    }

    private static void clearOnMainThread() {
        Window prev = appliedWindowRef != null ? appliedWindowRef.get() : null;
        appliedWindowRef = null;
        if (prev != null) {
            clearWindow(prev);
        }
        hadWindowFlagBefore = false;
        hadDecorFlagBefore = false;
        appRequestedClear = false;
    }

    private static void clearWindow(Window w) {
        if (w == null) return;
        clearingSelf = true;
        try {
            if (!hadWindowFlagBefore || appRequestedClear) {
                w.clearFlags(KEEP_FLAG);
            }
            if (!hadDecorFlagBefore) {
                View decor = w.peekDecorView();
                if (decor != null && decor.getKeepScreenOn()) {
                    decor.setKeepScreenOn(false);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            clearingSelf = false;
        }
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
