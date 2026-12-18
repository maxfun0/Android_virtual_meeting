package com.example.vcam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedHelpers;

/**
 * Centralized cross-process configuration cache for hooked target apps.
 * Reads and updates switch flags exclusively via OutProvider backed by
 * SharedPreferences in the VCAM module app — no .jpg flag files are used.
 */
public class VcamConfig {

    public static final String ACTION_CONFIG_CHANGED = "com.example.vcam.CONFIG_CHANGED";
    private static final Uri PROVIDER_URI = Uri.parse("content://com.example.vcam.out");
    private static final long CACHE_TTL_MS = 400;
    private static final long SAVE_THROTTLE_MS = 1500;

    private static volatile Context appContext = null;
    private static final AtomicBoolean receiverRegistered = new AtomicBoolean(false);
    private static final AtomicBoolean refreshInFlight = new AtomicBoolean(false);

    private static final ExecutorService refreshExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vcam-cfg-refresh");
        t.setDaemon(true);
        return t;
    });

    private static volatile long lastRefreshMs = 0;
    private static volatile long lastSaveMs = 0;
    private static volatile boolean disabled = false;
    private static volatile boolean rawPlaySound = false;
    private static volatile boolean rawMicEnabled = false;
    private static volatile boolean rawSensorLand = false;
    private static volatile boolean rawPreviewRotate = false;

    private static volatile boolean playSound = false;
    private static volatile boolean micEnabled = false;
    private static volatile boolean sensorLand = false;
    private static volatile boolean previewRotate = false;
    private static volatile boolean resumeProgress = false;
    private static volatile long savedProgressUs = 0L;
    private static volatile boolean hasVideo = false;
    private static volatile boolean initialized = false;

    public static void init(Context ctx) {
        if (ctx == null) return;
        appContext = ctx.getApplicationContext();
        forceRefresh();
        if (receiverRegistered.compareAndSet(false, true)) {
            try {
                BroadcastReceiver r = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent i) {
                        scheduleAsyncRefresh(true);
                    }
                };
                IntentFilter filter = new IntentFilter(ACTION_CONFIG_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) {
                    appContext.registerReceiver(r, filter, 2); // RECEIVER_EXPORTED
                } else {
                    appContext.registerReceiver(r, filter);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static Context getContext() {
        if (appContext == null) {
            try {
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object app = XposedHelpers.callStaticMethod(at, "currentApplication");
                if (app instanceof Context) {
                    appContext = ((Context) app).getApplicationContext();
                }
            } catch (Throwable ignored) {
            }
        }
        return appContext;
    }

    public static void forceRefresh() {
        lastRefreshMs = 0;
        doRefreshSync();
    }

    private static void scheduleAsyncRefresh(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && (now - lastRefreshMs < CACHE_TTL_MS)) return;
        if (!refreshInFlight.compareAndSet(false, true)) return;
        try {
            refreshExecutor.execute(() -> {
                try {
                    doRefreshSync();
                } finally {
                    refreshInFlight.set(false);
                }
            });
        } catch (Throwable ignored) {
            refreshInFlight.set(false);
        }
    }

    public static void refreshIfNeeded() {
        if (!initialized) {
            long now = System.currentTimeMillis();
            if (now - lastRefreshMs >= CACHE_TTL_MS) {
                doRefreshSync();
            }
            return;
        }
        scheduleAsyncRefresh(false);
    }

    /**
     * One-tap temporary disable / restore triggered directly from the in-app floating pill.
     * Applies immediately in-memory and persists to OutProvider asynchronously.
     */
    public static void setDisabledFromOverlay(boolean newDisabled) {
        boolean prevDisabled = disabled;
        boolean prevMic = micEnabled;
        boolean prevPlaySound = playSound;
        boolean prevPreviewRotate = previewRotate;

        disabled = newDisabled;
        boolean active = !newDisabled && hasVideo;
        playSound = active && rawPlaySound;
        sensorLand = active && rawSensorLand;
        previewRotate = active && rawPreviewRotate;
        micEnabled = active && rawMicEnabled;
        boolean micRuntimeActive = micEnabled && AudioInjector.isVideoSessionActive();
        AudioInjector.updateNativeMicActive(micRuntimeActive);
        lastRefreshMs = System.currentTimeMillis();

        if (prevMic != micEnabled) {
            AudioInjector.onMicSwitchChanged(micEnabled);
        }
        AudioInjector.onLocalMonitorChanged(playSound && micRuntimeActive);
        if (prevPreviewRotate != previewRotate) {
            HookMain.triggerPreviewRotationCheck();
        }
        if (prevPlaySound != playSound || prevMic != micEnabled) {
            LocalSoundPlayer.syncState();
        }
        if (prevDisabled != newDisabled) {
            if (newDisabled) {
                HookMain.onModuleTemporarilyDisabled(true);
            } else {
                HookMain.onModuleReenabledFromOverlay();
            }
        }

        try {
            refreshExecutor.execute(() -> {
                Context ctx = getContext();
                if (ctx == null) return;
                try {
                    Bundle extras = new Bundle();
                    extras.putBoolean(OutProvider.KEY_DISABLED, newDisabled);
                    ctx.getContentResolver().call(PROVIDER_URI, "setDisabled", null, extras);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * One-tap live toggle for local preview counter-rotation directly from the floating pill.
     * Applies immediately in-memory and persists to OutProvider asynchronously.
     */
    public static void setPreviewRotateFromOverlay(boolean enabled) {
        rawPreviewRotate = enabled;
        boolean active = !disabled && hasVideo;
        previewRotate = active && enabled;
        lastRefreshMs = System.currentTimeMillis();
        HookMain.triggerPreviewRotationCheck();
        try {
            refreshExecutor.execute(() -> {
                Context ctx = getContext();
                if (ctx == null) return;
                try {
                    Bundle extras = new Bundle();
                    extras.putBoolean(OutProvider.KEY_PREVIEW_ROTATE, enabled);
                    ctx.getContentResolver().call(PROVIDER_URI, "setPreviewRotate", null, extras);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void doRefreshSync() {
        lastRefreshMs = System.currentTimeMillis();
        Context ctx = getContext();
        if (ctx == null) return;

        boolean prevDisabled = disabled;
        boolean prevMic = micEnabled;
        boolean prevPlaySound = playSound;
        boolean prevPreviewRotate = previewRotate;
        try {
            Bundle b = ctx.getContentResolver().call(PROVIDER_URI, "getFlags", null, null);
            if (b != null) {
                boolean dis = b.getBoolean(OutProvider.KEY_DISABLED, false);
                boolean hv = b.getBoolean("has_video", false);
                if (!hv) {
                    hv = localVideoExists();
                }
                disabled = dis;
                hasVideo = hv;
                rawPlaySound = b.getBoolean(OutProvider.KEY_PLAY_SOUND, false);
                rawSensorLand = b.getBoolean(OutProvider.KEY_SENSOR_LAND, false);
                rawPreviewRotate = b.getBoolean(OutProvider.KEY_PREVIEW_ROTATE, false);
                rawMicEnabled = b.getBoolean(OutProvider.KEY_MIC_ENABLED, false);
                resumeProgress = b.getBoolean(OutProvider.KEY_RESUME_PROGRESS, false);
                savedProgressUs = Math.max(0L, b.getLong(OutProvider.KEY_SAVED_POS_US, 0L));

                boolean active = !dis && hv;
                boolean ps = active && rawPlaySound;
                playSound = ps;
                sensorLand = active && rawSensorLand;
                previewRotate = active && rawPreviewRotate;
                boolean mic = active && rawMicEnabled;
                micEnabled = mic;
                boolean micRuntimeActive = mic && AudioInjector.isVideoSessionActive();
                AudioInjector.updateNativeMicActive(micRuntimeActive);

                AudioInjector.onLocalMonitorChanged(ps && micRuntimeActive);
                if (initialized) {
                    if (prevDisabled != dis) {
                        if (dis) {
                            HookMain.onModuleTemporarilyDisabled(PlaybackOverlay.shouldStayVisible());
                        } else {
                            PlaybackOverlay.onExternalReenabled();
                        }
                    }
                    if (prevMic != mic) {
                        AudioInjector.onMicSwitchChanged(mic);
                    }
                    if (prevPreviewRotate != previewRotate || prevDisabled != dis) {
                        HookMain.triggerPreviewRotationCheck();
                    }
                    if (prevPlaySound != ps || prevMic != mic || prevDisabled != dis) {
                        LocalSoundPlayer.syncState();
                    }
                } else if (ps) {
                    LocalSoundPlayer.syncState();
                }
                initialized = true;
            }
        } catch (Throwable ignored) {
        }
    }

    public static void saveProgressAsync(long posUs, boolean force) {
        long clamped = Math.max(0L, posUs);
        savedProgressUs = clamped;
        long now = System.currentTimeMillis();
        if (!force && (now - lastSaveMs < SAVE_THROTTLE_MS)) return;
        lastSaveMs = now;
        try {
            refreshExecutor.execute(() -> {
                Context ctx = getContext();
                if (ctx == null) return;
                try {
                    Bundle extras = new Bundle();
                    extras.putLong(OutProvider.KEY_SAVED_POS_US, clamped);
                    ctx.getContentResolver().call(PROVIDER_URI, "saveProgress", null, extras);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static boolean localVideoExists() {
        try {
            if (HookMain.video_path != null && new File(HookMain.video_path + "virtual.mp4").exists()) {
                return true;
            }
            return new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/virtual.mp4").exists();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isDisabled() {
        refreshIfNeeded();
        return disabled;
    }

    public static boolean isPlaySound() {
        refreshIfNeeded();
        return playSound;
    }

    public static boolean isMicEnabled() {
        refreshIfNeeded();
        return micEnabled;
    }

    public static boolean isSensorLand() {
        refreshIfNeeded();
        return sensorLand;
    }

    public static boolean isPreviewRotate() {
        refreshIfNeeded();
        return previewRotate;
    }

    public static boolean isResumeProgress() {
        refreshIfNeeded();
        return resumeProgress;
    }

    public static long getSavedProgressUs() {
        refreshIfNeeded();
        return savedProgressUs;
    }

    public static boolean hasVideo() {
        refreshIfNeeded();
        return hasVideo;
    }
}
