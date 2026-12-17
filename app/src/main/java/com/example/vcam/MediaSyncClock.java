package com.example.vcam;

import android.os.SystemClock;

/**
 * Shared monotonic A/V synchronization clock, total/remaining duration tracker,
 * and progress memory within the hooked process.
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
    private static long mediaDurationUs = 0;
    private static boolean playbackCompleted = false;

    // Remembered playback position for resume-on-reopen
    private static long savedPositionUs = 0L;
    private static boolean hasInMemorySaved = false;
    private static boolean interruptedByBackgroundOrLock = false;
    private static long interruptTimeMs = 0L;
    private static final long INTERRUPT_RESUME_WINDOW_MS = 10 * 60 * 1000L;

    public static void setDurationUs(long durationUs) {
        if (durationUs <= 0L) return;
        synchronized (LOCK) {
            if (durationUs > mediaDurationUs || mediaDurationUs <= 0L) {
                mediaDurationUs = durationUs;
            }
        }
    }

    public static long getDurationUs() {
        synchronized (LOCK) {
            return mediaDurationUs;
        }
    }

    public static void onPlaybackCompleted() {
        synchronized (LOCK) {
            playbackCompleted = true;
            audioActive = false;
            if (mediaDurationUs > 0L) {
                videoPtsUs = mediaDurationUs;
                videoUpdateNs = SystemClock.elapsedRealtimeNanos();
            }
            // Reset persisted progress to 0 so reopening camera starts fresh instead of stuck at EOF
            savedPositionUs = 0L;
            hasInMemorySaved = true;
        }
        VcamConfig.saveProgressAsync(0L, true);
        PlaybackOverlay.onPlaybackCompleted();
    }

    public static void clearPlaybackCompleted() {
        synchronized (LOCK) {
            playbackCompleted = false;
        }
    }

    public static void markBackgroundInterrupted() {
        saveCurrentProgressNow();
        synchronized (LOCK) {
            if (!playbackCompleted) {
                interruptedByBackgroundOrLock = true;
                interruptTimeMs = SystemClock.elapsedRealtime();
            }
        }
    }

    public static void clearBackgroundInterrupted() {
        synchronized (LOCK) {
            interruptedByBackgroundOrLock = false;
            interruptTimeMs = 0L;
        }
    }

    public static boolean consumeBackgroundInterrupted() {
        synchronized (LOCK) {
            boolean valid = interruptedByBackgroundOrLock
                    && !playbackCompleted
                    && (SystemClock.elapsedRealtime() - interruptTimeMs) <= INTERRUPT_RESUME_WINDOW_MS;
            interruptedByBackgroundOrLock = false;
            interruptTimeMs = 0L;
            return valid;
        }
    }

    public static boolean isPlaybackCompleted() {
        synchronized (LOCK) {
            return playbackCompleted;
        }
    }

    public static void onAudioPlayed(long mediaPtsUs, int epoch) {
        long now = SystemClock.elapsedRealtimeNanos();
        long pts = Math.max(0L, mediaPtsUs);
        synchronized (LOCK) {
            playbackCompleted = false;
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
        boolean completed;
        synchronized (LOCK) {
            audioActive = false;
            completed = playbackCompleted;
            toSave = completed ? 0L : savedPositionUs;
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
            playbackCompleted = false;
            videoPtsUs = pts;
            videoUpdateNs = now;
            if (durationUs > 0L) {
                mediaDurationUs = durationUs;
            }
            if (mediaDurationUs > 500_000L && pts >= mediaDurationUs - 300_000L) {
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
            if (playbackCompleted || (mediaDurationUs > 500_000L && pts >= mediaDurationUs - 300_000L)) {
                pts = 0L;
            }
            savedPositionUs = pts;
            hasInMemorySaved = true;
        }
        VcamConfig.saveProgressAsync(pts, true);
    }

    public static void saveCurrentProgressNow() {
        if (isPlaybackCompleted()) {
            saveProgressNow(0L);
            return;
        }
        long cur = getCurrentPositionUs();
        if (cur > 0L) {
            saveProgressNow(cur);
        }
    }

    /** Reset playback anchor to 0 (used when "从头播放" starts a new camera session). */
    public static void resetToStart() {
        long now = SystemClock.elapsedRealtimeNanos();
        synchronized (LOCK) {
            playbackCompleted = false;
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
            playbackCompleted = false;
            savedPositionUs = 0L;
            hasInMemorySaved = true;
            videoPtsUs = 0L;
            videoUpdateNs = 0L;
            mediaDurationUs = 0L;
        }
        VcamConfig.saveProgressAsync(0L, true);
    }

    /**
     * Best resume timestamp in microseconds when "继续上次进度播放" is ON.
     */
    public static long getResumeStartUs() {
        synchronized (LOCK) {
            if (playbackCompleted) {
                return 0L;
            }
        }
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
            playbackCompleted = false;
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
            if (playbackCompleted) return mediaDurationUs > 0L ? mediaDurationUs : videoPtsUs;
            long deltaNs = now - videoUpdateNs;
            if (deltaNs > VIDEO_STALE_NS) return -1L;
            long pos = videoPtsUs + Math.max(0L, deltaNs / 1000L);
            if (mediaDurationUs > 0L && pos > mediaDurationUs) {
                pos = mediaDurationUs;
            }
            return pos;
        }
    }

    /** Best current playback position (mic audio master > local speaker player > video > saved). */
    public static long getCurrentPositionUs() {
        synchronized (LOCK) {
            if (playbackCompleted && mediaDurationUs > 0L) {
                return mediaDurationUs;
            }
        }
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

    /** Remaining playback duration in microseconds. */
    public static long getRemainingUs() {
        synchronized (LOCK) {
            if (playbackCompleted) return 0L;
        }
        long dur = getDurationUs();
        if (dur <= 0L) return 0L;
        long cur = getCurrentPositionUs();
        return Math.max(0L, dur - cur);
    }
}
