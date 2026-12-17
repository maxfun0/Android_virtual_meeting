package com.example.vcam;

import android.os.SystemClock;

/**
 * Shared monotonic A/V synchronization clock and progress memory within the hooked process.
 *
 * - Supports both "从头播放" (restart from 0 on camera open) and "继续上次进度播放"
 *   (resume from saved in-memory / cross-process progress on camera open).
 * - When AudioInjector is active, audio is the master clock (AV_SYNC_AUDIO_MASTER).
 */
public class MediaSyncClock {

    private static final long AUDIO_STALE_NS = 350_000_000L; // 350ms
    private static final long VIDEO_STALE_NS = 500_000_000L; // 500ms

    private static final Object LOCK = new Object();

    private static boolean audioActive = false;
    private static long audioPtsUs = 0;
    private static long audioUpdateNs = 0;
    private static int audioEpoch = 0;

    private static long videoPtsUs = 0;
    private static long videoUpdateNs = 0;
    private static long videoDurationUs = 0;

    // Remembered playback position for resume-on-reopen
    private static long savedPositionUs = 0L;
    private static boolean hasInMemorySaved = false;

    public static void onAudioPlayed(long mediaPtsUs, int epoch) {
        long now = SystemClock.elapsedRealtimeNanos();
        long pts = Math.max(0L, mediaPtsUs);
        synchronized (LOCK) {
            audioActive = true;
            audioPtsUs = pts;
            audioUpdateNs = now;
            audioEpoch = epoch;
            savedPositionUs = pts;
            hasInMemorySaved = true;
        }
        VcamConfig.saveProgressAsync(pts, false);
    }

    public static void onAudioStopped() {
        long toSave;
        synchronized (LOCK) {
            audioActive = false;
            toSave = savedPositionUs;
        }
        if (toSave > 0L) {
            VcamConfig.saveProgressAsync(toSave, true);
        }
    }

    public static boolean isAudioActive() {
        long now = SystemClock.elapsedRealtimeNanos();
        synchronized (LOCK) {
            if (!audioActive) return false;
            if (now - audioUpdateNs > AUDIO_STALE_NS) {
                audioActive = false;
                return false;
            }
            return true;
        }
    }

    /** Returns interpolated audio master PTS in microseconds, or -1 if audio is inactive. */
    public static long getAudioMasterPtsUs() {
        long now = SystemClock.elapsedRealtimeNanos();
        synchronized (LOCK) {
            if (!audioActive) return -1L;
            long deltaNs = now - audioUpdateNs;
            if (deltaNs > AUDIO_STALE_NS) {
                audioActive = false;
                return -1L;
            }
            long deltaUs = Math.max(0L, Math.min(deltaNs / 1000L, 120_000L));
            return audioPtsUs + deltaUs;
        }
    }

    public static int getAudioEpoch() {
        synchronized (LOCK) {
            return audioEpoch;
        }
    }

    public static void onVideoFrame(long ptsUs, long durationUs) {
        long now = SystemClock.elapsedRealtimeNanos();
        long pts = Math.max(0L, ptsUs);
        synchronized (LOCK) {
            videoPtsUs = pts;
            videoUpdateNs = now;
            if (durationUs > 0) {
                videoDurationUs = durationUs;
            }
            // Wrap near-EOF back to 0 so resuming never lands at the very end
            if (videoDurationUs > 500_000L && pts >= videoDurationUs - 300_000L) {
                savedPositionUs = 0L;
            } else {
                savedPositionUs = pts;
            }
            hasInMemorySaved = true;
        }
        VcamConfig.saveProgressAsync(savedPositionUs, false);
    }

    /** Force-persist current playback position (e.g. when camera or preview stops). */
    public static void saveProgressNow(long ptsUs) {
        long pts = Math.max(0L, ptsUs);
        synchronized (LOCK) {
            if (videoDurationUs > 500_000L && pts >= videoDurationUs - 300_000L) {
                pts = 0L;
            }
            savedPositionUs = pts;
            hasInMemorySaved = true;
        }
        VcamConfig.saveProgressAsync(pts, true);
    }

    public static void saveCurrentProgressNow() {
        long cur = getCurrentPositionUs();
        if (cur > 0L) {
            saveProgressNow(cur);
        }
    }

    /** Reset playback anchor to 0 (used when "从头播放" starts a new camera session or material changes). */
    public static void resetToStart() {
        long now = SystemClock.elapsedRealtimeNanos();
        synchronized (LOCK) {
            videoPtsUs = 0L;
            videoUpdateNs = now;
            if (audioActive) {
                audioPtsUs = 0L;
                audioUpdateNs = now;
                audioEpoch++;
            }
        }
    }

    /** Clear persisted progress (e.g., when a new virtual.mp4 is synced). */
    public static void resetSavedProgress() {
        synchronized (LOCK) {
            savedPositionUs = 0L;
            hasInMemorySaved = true;
            videoPtsUs = 0L;
            videoUpdateNs = 0L;
            videoDurationUs = 0L;
        }
        VcamConfig.saveProgressAsync(0L, true);
    }

    /**
     * Best resume timestamp in microseconds when "继续上次进度播放" is ON:
     * live audio master (if running) > live local sound > in-memory saved > persisted SharedPreferences.
     */
    public static long getResumeStartUs() {
        long a = getAudioMasterPtsUs();
        if (a > 0L) return a;
        long ls = LocalSoundPlayer.getCurrentPositionUs();
        if (ls > 0L) return ls;
        synchronized (LOCK) {
            if (hasInMemorySaved) {
                return Math.max(0L, savedPositionUs);
            }
        }
        return Math.max(0L, VcamConfig.getSavedProgressUs());
    }

    /** Anchor video position immediately when resuming so audio/preview align on frame 0. */
    public static void anchorPosition(long posUs) {
        long now = SystemClock.elapsedRealtimeNanos();
        long pts = Math.max(0L, posUs);
        synchronized (LOCK) {
            videoPtsUs = pts;
            videoUpdateNs = now;
            savedPositionUs = pts;
            hasInMemorySaved = true;
        }
    }

    /** Returns current video position in microseconds if video played recently, else -1. */
    public static long getRecentVideoPtsUs() {
        long now = SystemClock.elapsedRealtimeNanos();
        synchronized (LOCK) {
            if (videoUpdateNs == 0) return -1L;
            long deltaNs = now - videoUpdateNs;
            if (deltaNs > VIDEO_STALE_NS) return -1L;
            long pos = videoPtsUs + Math.max(0L, deltaNs / 1000L);
            if (videoDurationUs > 0 && pos >= videoDurationUs) {
                pos = pos % videoDurationUs;
            }
            return pos;
        }
    }

    /** Best current playback position (mic audio master > local speaker player > video > saved). */
    public static long getCurrentPositionUs() {
        long a = getAudioMasterPtsUs();
        if (a >= 0) return a;
        long localSound = LocalSoundPlayer.getCurrentPositionUs();
        if (localSound >= 0) return localSound;
        long v = getRecentVideoPtsUs();
        if (v >= 0) return v;
        synchronized (LOCK) {
            if (hasInMemorySaved) return Math.max(0L, savedPositionUs);
        }
        return Math.max(0L, VcamConfig.getSavedProgressUs());
    }
}
