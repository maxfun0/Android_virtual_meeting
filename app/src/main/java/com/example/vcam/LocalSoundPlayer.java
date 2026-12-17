package com.example.vcam;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;

/**
 * Dedicated local audio player for the "播放视频声音" (play_sound) switch when
 * mic injection is OFF (when mic injection is ON, AudioInjector's LocalMicMonitor
 * directly plays the exact injected PCM frames for sample-accurate local monitoring).
 */
public class LocalSoundPlayer {

    private static final String TAG = "VCAM_SOUND";
    private static final Object LOCK = new Object();

    private static volatile boolean videoSessionActive = false;
    private static MediaPlayer player = null;
    private static ParcelFileDescriptor activePfd = null;
    private static boolean prepared = false;
    private static String activeSourceKey = null;

    public static void onVideoStarted() {
        videoSessionActive = true;
        syncState();
    }

    public static void onVideoStopped() {
        long pos = getCurrentPositionUs();
        if (pos > 0L) {
            MediaSyncClock.saveProgressNow(pos);
        }
        videoSessionActive = false;
        stopInternal();
    }

    public static void seekToUs(long posUs) {
        synchronized (LOCK) {
            if (player != null && prepared) {
                try {
                    int targetMs = (int) Math.max(0L, posUs / 1000L);
                    int durMs = player.getDuration();
                    if (durMs <= 0 || targetMs < durMs) {
                        player.seekTo(targetMs);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void onPlaySoundChanged(boolean enabled) {
        if (enabled) {
            syncState();
        } else {
            stopInternal();
        }
    }

    public static boolean isPlaying() {
        synchronized (LOCK) {
            try {
                return player != null && prepared && player.isPlaying();
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    /** Current local audio position in microseconds, or -1 if not actively playing. */
    public static long getCurrentPositionUs() {
        synchronized (LOCK) {
            try {
                if (player != null && prepared && player.isPlaying()) {
                    int posMs = player.getCurrentPosition();
                    if (posMs >= 0) {
                        return posMs * 1000L;
                    }
                }
            } catch (Throwable ignored) {
            }
            return -1L;
        }
    }

    public static void syncState() {
        boolean shouldPlay = videoSessionActive
                && !VcamConfig.isDisabled()
                && VcamConfig.hasVideo()
                && VcamConfig.isPlaySound()
                && !VcamConfig.isMicEnabled();
        if (!shouldPlay) {
            stopInternal();
            return;
        }
        startInternal();
    }

    private static boolean isInCommMode() {
        try {
            Context ctx = VcamConfig.getContext();
            if (ctx != null) {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int mode = am.getMode();
                    return mode == AudioManager.MODE_IN_COMMUNICATION
                            || mode == AudioManager.MODE_IN_CALL;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void startInternal() {
        synchronized (LOCK) {
            String localPath = resolveLocalVideoPath();
            boolean commMode = isInCommMode();
            String sourceKey = (localPath != null ? localPath : "provider://virtual.mp4")
                    + (commMode ? "|comm" : "|media");
            if (player != null && sourceKey.equals(activeSourceKey)) {
                try {
                    player.setVolume(1.0f, 1.0f);
                    if (prepared && !player.isPlaying() && !MediaSyncClock.isPlaybackCompleted()) {
                        long syncMs = MediaSyncClock.getCurrentPositionUs() / 1000L;
                        int durMs = player.getDuration();
                        if (durMs > 0 && syncMs < durMs) {
                            player.seekTo((int) Math.max(0L, syncMs));
                        }
                        player.start();
                    }
                } catch (Throwable ignored) {
                }
                return;
            }

            releaseLocked();

            MediaPlayer mp = new MediaPlayer();
            ParcelFileDescriptor pfd = null;
            try {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(commMode ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                                : AudioAttributes.USAGE_MEDIA)
                        .setContentType(commMode ? AudioAttributes.CONTENT_TYPE_SPEECH
                                : AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build());
                mp.setLooping(false);
                mp.setVolume(1.0f, 1.0f);

                if (localPath != null) {
                    mp.setDataSource(localPath);
                } else {
                    Context ctx = VcamConfig.getContext();
                    if (ctx == null) {
                        mp.release();
                        return;
                    }
                    pfd = ctx.getContentResolver().openFileDescriptor(
                            Uri.parse("content://com.example.vcam.out/virtual.mp4"), "r");
                    if (pfd == null) {
                        mp.release();
                        return;
                    }
                    mp.setDataSource(pfd.getFileDescriptor());
                }

                player = mp;
                activePfd = pfd;
                activeSourceKey = sourceKey;
                prepared = false;

                mp.setOnPreparedListener(readyMp -> {
                    synchronized (LOCK) {
                        if (player != readyMp) return;
                        prepared = true;
                        try {
                            readyMp.setVolume(1.0f, 1.0f);
                            long syncMs = MediaSyncClock.getCurrentPositionUs() / 1000L;
                            int durMs = readyMp.getDuration();
                            if (durMs > 0) {
                                MediaSyncClock.setDurationUs(durMs * 1000L);
                            }
                            if (syncMs > 100 && durMs > 0 && syncMs < durMs) {
                                readyMp.seekTo((int) syncMs);
                            }
                            readyMp.start();
                        } catch (Throwable t) {
                            Log.w(TAG, "start failed: " + t);
                        }
                    }
                });

                mp.setOnCompletionListener(doneMp -> {
                    synchronized (LOCK) {
                        if (player == doneMp) {
                            if (MediaSyncClock.getRecentVideoPtsUs() < 0L) {
                                MediaSyncClock.onPlaybackCompleted();
                            }
                        }
                    }
                });

                mp.setOnErrorListener((errMp, what, extra) -> {
                    synchronized (LOCK) {
                        if (player == errMp) {
                            releaseLocked();
                        }
                    }
                    return true;
                });

                mp.prepareAsync();
            } catch (Throwable t) {
                Log.w(TAG, "init failed: " + t);
                try { mp.release(); } catch (Throwable ignored) {}
                try { if (pfd != null) pfd.close(); } catch (Throwable ignored) {}
                player = null;
                activePfd = null;
                activeSourceKey = null;
                prepared = false;
            }
        }
    }

    private static void stopInternal() {
        synchronized (LOCK) {
            releaseLocked();
        }
    }

    private static void releaseLocked() {
        if (player != null) {
            try {
                if (prepared && player.isPlaying()) {
                    player.stop();
                }
            } catch (Throwable ignored) {
            }
            try {
                player.release();
            } catch (Throwable ignored) {
            }
            player = null;
        }
        if (activePfd != null) {
            try {
                activePfd.close();
            } catch (Throwable ignored) {
            }
            activePfd = null;
        }
        activeSourceKey = null;
        prepared = false;
    }

    private static String resolveLocalVideoPath() {
        try {
            if (HookMain.video_path != null && !HookMain.video_path.isEmpty()) {
                File f = new File(HookMain.video_path + "virtual.mp4");
                if (f.exists() && f.length() > 0) return f.getAbsolutePath();
            }
            Context ctx = VcamConfig.getContext();
            if (ctx != null) {
                File priv = new File(ctx.getFilesDir(), "Camera1/virtual.mp4");
                if (priv.exists() && priv.length() > 0) return priv.getAbsolutePath();
            }
            File dcim = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/virtual.mp4");
            if (dcim.exists() && dcim.length() > 0) return dcim.getAbsolutePath();
        } catch (Throwable ignored) {
        }
        return null;
    }
}
