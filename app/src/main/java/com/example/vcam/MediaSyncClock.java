package com.example.vcam;

import android.os.SystemClock;

/**
 * Shared monotonic A/V synchronization clock within the hooked process.
 *
 * - When AudioInjector is actively delivering PCM to OpenSL ES / AAudio / AudioRecord,
 *   audio is the master clock (AV_SYNC_AUDIO_MASTER) so video stays lip-synced to the
 *   hardware audio capture rate and loops in exact lockstep via audioEpoch.
 * - When mic injection is OFF, VideoToFrames tracks its own monotonic position and
 *   publishes videoPtsUs so toggling mic injection ON mid-video causes audio to seek
 *   straight to the current video timestamp.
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

    public static void onAudioPlayed(long mediaPtsUs, int epoch) {
        long now = SystemClock.elapsedRealtimeNanos();
        synchronized (LOCK) {
            audioActive = true;
            audioPtsUs = Math.max(0L, mediaPtsUs);
            audioUpdateNs = now;
            audioEpoch = epoch;
        }
    }

    public static void onAudioStopped() {
        synchronized (LOCK) {
            audioActive = false;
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
        synchronized (LOCK) {
            videoPtsUs = Math.max(0L, ptsUs);
            videoUpdateNs = now;
            if (durationUs > 0) {
                videoDurationUs = durationUs;
            }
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

    /** Best current playback position (mic audio master > local speaker player > video). */
    public static long getCurrentPositionUs() {
        long a = getAudioMasterPtsUs();
        if (a >= 0) return a;
        long localSound = LocalSoundPlayer.getCurrentPositionUs();
        if (localSound >= 0) return localSound;
        long v = getRecentVideoPtsUs();
        return Math.max(0L, v);
    }
}
