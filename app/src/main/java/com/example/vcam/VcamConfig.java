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
 * Reads all switch flags exclusively from OutProvider ("getFlags") backed by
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
    private static volatile boolean playSound = false;
    private static volatile boolean micEnabled = false;
    private static volatile boolean sensorLand = false;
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

    private static void doRefreshSync() {
        lastRefreshMs = System.currentTimeMillis();
        Context ctx = getContext();
        if (ctx == null) return;

        boolean prevDisabled = disabled;
        boolean prevMic = micEnabled;
        boolean prevPlaySound = playSound;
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
                boolean active = !dis && hv;
                boolean ps = active && b.getBoolean(OutProvider.KEY_PLAY_SOUND, false);
                playSound = ps;
                sensorLand = active && b.getBoolean(OutProvider.KEY_SENSOR_LAND, false);
                resumeProgress = b.getBoolean(OutProvider.KEY_RESUME_PROGRESS, false);
                savedProgressUs = Math.max(0L, b.getLong(OutProvider.KEY_SAVED_POS_US, 0L));
                boolean mic = active && b.getBoolean(OutProvider.KEY_MIC_ENABLED, false);
                micEnabled = mic;

                if (initialized) {
                    if (prevDisabled != dis && dis) {
                        ScreenKeepAwake.onVideoStopped();
                    }
                    if (prevMic != mic) {
                        AudioInjector.onMicSwitchChanged(mic);
                    }
                    if (prevPlaySound != ps) {
                        LocalSoundPlayer.onPlaySoundChanged(ps);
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
