package com.example.vcam;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XposedBridge;

/**
 * High-quality mic audio injector for android_virtual_cam.
 * - Multi-path capture support: OpenSL ES, AAudio, Native libaudioclient, Java AudioRecord
 * - 24-tap 64-phase Blackman-windowed Sinc FIR stateful resampler (anti-aliasing, zero drift)
 * - Smooth envelope AGC + soft-knee limiter + 5ms fade-in (no pumping/clipping/clicks)
 * - Seamless decoder-flush looping + shared MediaSyncClock A/V lip-sync
 */
public class AudioInjector {

    private static final String TAG = "VCAM_MIC";

    private static final class PcmChunk {
        final byte[] data;
        final long startPtsUs;
        final int epoch;

        PcmChunk(byte[] data, long startPtsUs, int epoch) {
            this.data = data;
            this.startPtsUs = startPtsUs;
            this.epoch = epoch;
        }
    }

    // Tight ~120ms max queue (12 x 10ms chunks) keeps latency low while absorbing jitter
    private static final LinkedBlockingQueue<PcmChunk> pcmQueue =
            new LinkedBlockingQueue<>(12);

    private static final AtomicBoolean nativeLoaded = new AtomicBoolean(false);
    private static final AtomicInteger resetSeq = new AtomicInteger(0);
    private static final Object fillLock = new Object();

    private static final ThreadLocal<Integer> javaReadDepth = new ThreadLocal<>();

    private static volatile Context appContext = null;
    private static volatile Thread decodeThread = null;
    private static volatile boolean running = false;
    private static volatile boolean resetRequested = false;
    private static volatile long pendingSeekUs = 0L;

    private static volatile int targetSampleRate = 16000;
    private static volatile int targetChannels = 1;
    private static volatile int sourceSampleRate = 44100;
    private static volatile int sourceChannels = 2;
    private static volatile int sourcePcmEncoding = AudioFormat.ENCODING_PCM_16BIT;

    // Guarded by fillLock
    private static PcmChunk currentChunk = null;
    private static int currentPos = 0;
    private static int seenResetSeq = 0;

    private static volatile boolean loggedFirstRead = false;
    private static volatile boolean nativeReady = false;

    public static native void nativeInit();
    public static native void nativeSetMicActive(boolean active);

    public static void updateNativeMicActive(boolean active) {
        if (nativeReady) {
            try {
                nativeSetMicActive(active);
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isRunning() {
        return running;
    }

    // ---- Real-time Local Mic Monitor (non-blocking AudioTrack tap of exact injected PCM) ----
    private static final class MonitorPacket {
        final byte[] pcm16;
        final int sampleRate;
        final int channels;

        MonitorPacket(byte[] pcm16, int sampleRate, int channels) {
            this.pcm16 = pcm16;
            this.sampleRate = sampleRate;
            this.channels = channels;
        }
    }

    private static final LinkedBlockingQueue<MonitorPacket> monitorQueue =
            new LinkedBlockingQueue<>(24);
    private static final Object monitorLock = new Object();
    private static volatile boolean videoSessionActive = false;
    private static volatile boolean monitorEnabled = false;
    private static volatile Thread monitorThread = null;
    private static final Object monitorTrackLock = new Object();
    private static AudioTrack activeMonitorTrack = null;

    public static boolean isVideoSessionActive() {
        return videoSessionActive;
    }

    public static void onVideoStarted() {
        boolean wasActive = videoSessionActive;
        videoSessionActive = true;
        boolean micActive = isMicInjectEnabled() && hasVideoWithAudio();
        updateNativeMicActive(micActive);
        onLocalMonitorChanged(micActive && VcamConfig.isPlaySound());
        if (!wasActive && micActive) {
            logInfo("video opened -> mic inject & monitor armed");
        }
    }

    public static void onVideoStopped() {
        if (!videoSessionActive && !running && !monitorEnabled) {
            updateNativeMicActive(false);
            return;
        }
        long curPos = MediaSyncClock.getAudioMasterPtsUs();
        if (curPos > 0L) {
            MediaSyncClock.saveProgressNow(curPos);
        }
        videoSessionActive = false;
        updateNativeMicActive(false);
        monitorEnabled = false;
        stopInternal(true);
        logInfo("video closed -> mic inject & local monitor paused");
    }

    public static void onLocalMonitorChanged(boolean enabled) {
        boolean effective = enabled && videoSessionActive;
        monitorEnabled = effective;
        if (!effective) {
            stopLocalMonitor();
        }
    }

    private static void pauseLocalMonitorNow() {
        monitorQueue.clear();
        synchronized (monitorTrackLock) {
            if (activeMonitorTrack != null) {
                try {
                    if (activeMonitorTrack.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        activeMonitorTrack.pause();
                    }
                    activeMonitorTrack.flush();
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void enqueueLocalMonitor(byte[] src, int offset, int len, int rate, int ch) {
        if (!monitorEnabled || !videoSessionActive || len <= 0 || rate <= 0 || ch <= 0) return;
        byte[] copy = new byte[len];
        System.arraycopy(src, offset, copy, 0, len);
        if (!monitorQueue.offer(new MonitorPacket(copy, rate, ch))) {
            monitorQueue.poll();
            monitorQueue.offer(new MonitorPacket(copy, rate, ch));
        }
        ensureMonitorThreadStarted();
    }

    private static void ensureMonitorThreadStarted() {
        if (monitorThread != null && monitorThread.isAlive()) return;
        synchronized (monitorLock) {
            if (!monitorEnabled || !videoSessionActive) return;
            if (monitorThread != null && monitorThread.isAlive()) return;
            Thread t = new Thread(AudioInjector::monitorLoop, "vcam-mic-monitor");
            t.setDaemon(true);
            monitorThread = t;
            t.start();
        }
    }

    private static void stopLocalMonitor() {
        pauseLocalMonitorNow();
        synchronized (monitorLock) {
            Thread t = monitorThread;
            monitorThread = null;
            if (t != null) {
                t.interrupt();
            }
        }
    }

    static boolean isHeadsetOrBtConnected(AudioManager am) {
        if (am == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                AudioDeviceInfo commDev = am.getCommunicationDevice();
                if (commDev != null) {
                    int t = commDev.getType();
                    if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            || t == AudioDeviceInfo.TYPE_BLE_HEADSET
                            || t == AudioDeviceInfo.TYPE_BLE_SPEAKER
                            || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                            || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                            || t == AudioDeviceInfo.TYPE_USB_HEADSET
                            || t == AudioDeviceInfo.TYPE_USB_DEVICE) {
                        return true;
                    }
                    if (t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                            || t == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                        return false;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (am.isBluetoothScoOn() || am.isWiredHeadsetOn()) return true;
        } catch (Throwable ignored) {}
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                AudioDeviceInfo[] devs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                for (AudioDeviceInfo d : devs) {
                    if (d == null) continue;
                    int t = d.getType();
                    if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                            || t == AudioDeviceInfo.TYPE_BLE_HEADSET
                            || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                            || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                            || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Chooses the audio usage least likely to be silenced or trapped on the earpiece:
     * - Headset/BT active in VoIP mode -> USAGE_VOICE_COMMUNICATION
     * - No headset (speaker/earpiece) -> USAGE_MEDIA (loudspeaker, avoids VoIP HAL conflict & earpiece),
     *   falling back to USAGE_VOICE_COMMUNICATION only if STREAM_MUSIC volume is 0 while call volume > 0.
     */
    static boolean shouldUseCommUsage() {
        try {
            Context ctx = appContext != null ? appContext : VcamConfig.getContext();
            if (ctx == null) return false;
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            int mode = am.getMode();
            boolean inCallMode = (mode == AudioManager.MODE_IN_COMMUNICATION
                    || mode == AudioManager.MODE_IN_CALL);
            if (!inCallMode) return false;
            if (isHeadsetOrBtConnected(am)) return true;
            int musicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int callVol = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
            return musicVol == 0 && callVol > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String describeAudioEnv(AudioManager am, AudioTrack track) {
        StringBuilder sb = new StringBuilder();
        if (am != null) {
            try {
                sb.append("mode=").append(am.getMode())
                  .append(" spk=").append(am.isSpeakerphoneOn())
                  .append(" hs=").append(isHeadsetOrBtConnected(am))
                  .append(" vol(m=").append(am.getStreamVolume(AudioManager.STREAM_MUSIC))
                  .append("/").append(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
                  .append(",v=").append(am.getStreamVolume(AudioManager.STREAM_VOICE_CALL))
                  .append("/").append(am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL))
                  .append(")");
            } catch (Throwable ignored) {}
        }
        if (track != null && Build.VERSION.SDK_INT >= 23) {
            try {
                AudioDeviceInfo rd = track.getRoutedDevice();
                if (rd != null) {
                    sb.append(" routeType=").append(rd.getType())
                      .append("(").append(rd.getProductName()).append(")");
                } else {
                    sb.append(" routeType=null");
                }
            } catch (Throwable ignored) {}
        }
        return sb.toString();
    }

    private static float computePeakPcm16(byte[] pcm16) {
        int peak = 0;
        for (int i = 0; i + 1 < pcm16.length; i += 2) {
            int s = (short) ((pcm16[i + 1] << 8) | (pcm16[i] & 0xFF));
            int a = s < 0 ? -s : s;
            if (a > peak) peak = a;
        }
        return peak / 32768.0f;
    }

    /**
     * Converts arbitrary PCM16 (1/2/N ch, e.g. 16kHz mono) into 48kHz stereo PCM16
     * (or keeps native rate when dstRate == srcRate) for universal HAL compatibility.
     */
    private static byte[] convertMonitorPcm(byte[] pcm16, int srcRate, int srcCh, int dstRate, int dstCh) {
        if (srcCh <= 0 || srcRate <= 0 || pcm16.length < srcCh * 2) return new byte[0];
        int srcFrames = pcm16.length / (srcCh * 2);
        if (srcFrames <= 0) return new byte[0];
        if (srcRate == dstRate && srcCh == dstCh) return pcm16;

        int dstFrames = (srcRate == dstRate)
                ? srcFrames
                : Math.max(1, (int) Math.round(srcFrames * ((double) dstRate / (double) srcRate)));
        byte[] out = new byte[dstFrames * dstCh * 2];
        double ratio = (srcFrames > 1 && dstFrames > 1)
                ? ((double) (srcFrames - 1) / (double) (dstFrames - 1)) : 0.0;

        for (int i = 0; i < dstFrames; i++) {
            double pos = (srcRate == dstRate) ? i : (i * ratio);
            int idx0 = (int) pos;
            if (idx0 >= srcFrames) idx0 = srcFrames - 1;
            int idx1 = (idx0 + 1 < srcFrames) ? (idx0 + 1) : idx0;
            double frac = pos - idx0;

            for (int c = 0; c < dstCh; c++) {
                int sc = (c < srcCh) ? c : 0;
                int o0 = (idx0 * srcCh + sc) * 2;
                int o1 = (idx1 * srcCh + sc) * 2;
                short s0 = (short) ((pcm16[o0 + 1] << 8) | (pcm16[o0] & 0xFF));
                short s1 = (short) ((pcm16[o1 + 1] << 8) | (pcm16[o1] & 0xFF));
                int val = (int) Math.round(s0 + (s1 - s0) * frac);
                if (val > 32767) val = 32767;
                if (val < -32768) val = -32768;
                int outOff = (i * dstCh + c) * 2;
                out[outOff] = (byte) (val & 0xFF);
                out[outOff + 1] = (byte) ((val >> 8) & 0xFF);
            }
        }
        return out;
    }

    private static AudioTrack tryCreateMonitorTrack(int rate, int ch, boolean commUsage) {
        int chMask = (ch == 1) ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int minBuf = AudioTrack.getMinBufferSize(rate, chMask, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            minBuf = Math.max(2048, (rate * ch * 2) / 20);
        }
        int bufBytes = Math.max(minBuf * 2, (rate * ch * 2) / 8); // ~125ms buffer
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(commUsage ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                        : AudioAttributes.USAGE_MEDIA)
                .setContentType(commUsage ? AudioAttributes.CONTENT_TYPE_SPEECH
                        : AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        AudioFormat af = new AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(chMask)
                .build();
        AudioTrack created = new AudioTrack(
                attrs, af, bufBytes, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
        if (created.getState() != AudioTrack.STATE_INITIALIZED) {
            logInfo("[monitor] AudioTrack init failed: rate=" + rate + " ch=" + ch
                    + " usage=" + (commUsage ? "VOICE_COMM" : "MEDIA")
                    + " state=" + created.getState());
            try { created.release(); } catch (Throwable ignored) {}
            return null;
        }
        created.setVolume(AudioTrack.getMaxVolume());
        created.play();
        return created;
    }

    private static void releaseMonitorTrackSafe(AudioTrack t) {
        if (t == null) return;
        synchronized (monitorTrackLock) {
            if (activeMonitorTrack == t) {
                activeMonitorTrack = null;
            }
            try { t.pause(); } catch (Throwable ignored) {}
            try { t.flush(); } catch (Throwable ignored) {}
            try { t.stop(); } catch (Throwable ignored) {}
            try { t.release(); } catch (Throwable ignored) {}
        }
    }

    private static void monitorLoop() {
        AudioTrack track = null;
        int trackRate = 0;
        int trackCh = 0;
        boolean trackComm = false;
        boolean forceFallbackUsage = false;
        long lastModeCheckMs = 0L;
        int idleTimeouts = 0;
        int pktCount = 0;
        long totalBytesWritten = 0L;
        float maxPeak = 0f;
        boolean loggedSummary = false;

        AudioManager am = null;
        try {
            Context ctx = appContext != null ? appContext : VcamConfig.getContext();
            if (ctx != null) {
                am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            }
        } catch (Throwable ignored) {}

        try {
            while (monitorEnabled && videoSessionActive) {
                MonitorPacket pkt = monitorQueue.poll(120, TimeUnit.MILLISECONDS);
                if (!monitorEnabled || !videoSessionActive) break;
                if (pkt == null) {
                    idleTimeouts++;
                    if (track != null && idleTimeouts >= 4) {
                        pauseLocalMonitorNow();
                    }
                    if (idleTimeouts >= 25) {
                        break; // Release AudioTrack cleanly after ~3s of silence
                    }
                    continue;
                }
                idleTimeouts = 0;

                long now = System.currentTimeMillis();
                boolean wantComm = trackComm;
                if (track == null || now - lastModeCheckMs >= 1000L) {
                    wantComm = shouldUseCommUsage();
                    if (forceFallbackUsage) wantComm = !wantComm;
                    lastModeCheckMs = now;
                }

                if (track == null || wantComm != trackComm) {
                    if (track != null) {
                        releaseMonitorTrackSafe(track);
                        track = null;
                    }
                    // Prefer universal 48kHz stereo for best AudioFlinger/HAL compatibility,
                    // then fall back to native packet rate/ch and opposite AudioUsage if needed.
                    int[] tryRates = (pkt.sampleRate == 48000)
                            ? new int[]{48000} : new int[]{48000, pkt.sampleRate};
                    int[] tryChs = (pkt.channels == 1)
                            ? new int[]{2, 1} : new int[]{2, Math.min(2, pkt.channels)};
                    boolean[] tryUsages = new boolean[]{wantComm, !wantComm};

                    outer:
                    for (boolean u : tryUsages) {
                        for (int r : tryRates) {
                            for (int c : tryChs) {
                                AudioTrack cand = tryCreateMonitorTrack(r, c, u);
                                if (cand != null) {
                                    synchronized (monitorTrackLock) {
                                        if (!monitorEnabled || !videoSessionActive) {
                                            try { cand.stop(); } catch (Throwable ignored) {}
                                            try { cand.release(); } catch (Throwable ignored) {}
                                            break outer;
                                        }
                                        track = cand;
                                        activeMonitorTrack = cand;
                                    }
                                    trackRate = r;
                                    trackCh = c;
                                    trackComm = u;
                                    break outer;
                                }
                            }
                        }
                    }

                    if (track == null) {
                        logInfo("[monitor] ALL AudioTrack configs failed! " + describeAudioEnv(am, null));
                        Thread.sleep(300);
                        continue;
                    }
                    loggedSummary = false;
                    pktCount = 0;
                    totalBytesWritten = 0L;
                    maxPeak = 0f;
                    logInfo("[monitor] started " + trackRate + "Hz ch=" + trackCh
                            + " usage=" + (trackComm ? "VOICE_COMM" : "MEDIA")
                            + " state=" + track.getState() + " playState=" + track.getPlayState()
                            + " " + describeAudioEnv(am, track));
                } else if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                    try { track.play(); } catch (Throwable ignored) {}
                }

                float pk = computePeakPcm16(pkt.pcm16);
                if (pk > maxPeak) maxPeak = pk;

                byte[] payload = convertMonitorPcm(pkt.pcm16, pkt.sampleRate, pkt.channels, trackRate, trackCh);
                if (payload.length == 0) continue;

                if (!monitorEnabled || !videoSessionActive) break;
                int written = track.write(payload, 0, payload.length);
                if (!monitorEnabled || !videoSessionActive) break;
                if (written < 0) {
                    logInfo("[monitor] write error=" + written + " toggling usage fallback. "
                            + describeAudioEnv(am, track));
                    forceFallbackUsage = !forceFallbackUsage;
                    releaseMonitorTrackSafe(track);
                    track = null;
                    continue;
                }
                pktCount++;
                totalBytesWritten += written;
                if (!loggedSummary && pktCount >= 25) {
                    loggedSummary = true;
                    logInfo("[monitor] health pkts=" + pktCount + " bytes=" + totalBytesWritten
                            + " peak=" + String.format(java.util.Locale.US, "%.2f", maxPeak)
                            + " src=" + pkt.sampleRate + "Hz/" + pkt.channels + "ch"
                            + " " + describeAudioEnv(am, track));
                }
            }
        } catch (InterruptedException ignored) {
        } catch (Throwable t) {
            logInfo("local mic monitor error: " + t);
        } finally {
            if (track != null) {
                releaseMonitorTrackSafe(track);
            }
            synchronized (monitorLock) {
                if (monitorThread == Thread.currentThread()) {
                    monitorThread = null;
                }
            }
        }
    }

    public static void logInfo(String msg) {
        Log.i(TAG, msg);
        try {
            XposedBridge.log("[VCAM][mic] " + msg);
        } catch (Throwable ignored) {
        }
    }

    public static void logFromNative(String msg) {
        Log.i("VCAM_NATIVE", msg);
        try {
            XposedBridge.log("[VCAM][native] " + msg);
        } catch (Throwable ignored) {
        }
    }

    public static int enterJavaRead() {
        Integer cur = javaReadDepth.get();
        int next = (cur == null ? 0 : cur) + 1;
        javaReadDepth.set(next);
        return next;
    }

    public static int exitJavaRead() {
        Integer cur = javaReadDepth.get();
        int next = Math.max(0, (cur == null ? 0 : cur) - 1);
        javaReadDepth.set(next);
        return next;
    }

    public static boolean isInJavaRead() {
        Integer cur = javaReadDepth.get();
        return cur != null && cur > 0;
    }

    private static boolean tryLoadAbsPair(String dirOrZipPrefix, StringBuilder errs) {
        String p1 = dirOrZipPrefix + "libshadowhook.so";
        String p2 = dirOrZipPrefix + "libvcam_audio.so";
        try {
            if (!dirOrZipPrefix.contains("!/")) {
                File f2 = new File(p2);
                if (!f2.exists()) {
                    errs.append(" [missing ").append(p2).append("]");
                    return false;
                }
                File f1 = new File(p1);
                if (f1.exists()) {
                    System.load(p1);
                }
            } else {
                try {
                    System.load(p1);
                } catch (Throwable t1) {
                    errs.append(" [zip sh: ").append(t1.getMessage()).append("]");
                }
            }
            System.load(p2);
            logInfo("loaded native via " + p2);
            return true;
        } catch (Throwable t) {
            errs.append(" [").append(p2).append(": ").append(t).append("]");
            return false;
        }
    }

    public static void loadNativeOnce(String modulePath, String pkgName) {
        if (!nativeLoaded.compareAndSet(false, true)) return;
        String proc = pkgName;
        try {
            String pn = android.app.Application.getProcessName();
            if (pn != null && !pn.isEmpty()) proc = pn;
        } catch (Throwable ignored) {
        }

        boolean loaded = false;
        StringBuilder errs = new StringBuilder();

        if (modulePath != null && !modulePath.isEmpty()) {
            File apk = new File(modulePath);
            File parent = apk.getParentFile();
            if (parent != null) {
                if (!loaded) loaded = tryLoadAbsPair(new File(parent, "lib/arm64/").getAbsolutePath() + "/", errs);
                if (!loaded) loaded = tryLoadAbsPair(new File(parent, "lib/arm64-v8a/").getAbsolutePath() + "/", errs);
            }
            if (!loaded) {
                loaded = tryLoadAbsPair(modulePath + "!/lib/arm64-v8a/", errs);
            }
        }

        if (!loaded) {
            try {
                try { System.loadLibrary("shadowhook"); } catch (Throwable ignored) {}
                System.loadLibrary("vcam_audio");
                loaded = true;
            } catch (Throwable t) {
                errs.append(" [loadLibrary: ").append(t).append("]");
            }
        }

        if (loaded) {
            try {
                nativeInit();
                nativeReady = true;
                updateNativeMicActive(videoSessionActive && VcamConfig.isMicEnabled() && VcamConfig.hasVideo());
                logInfo("nativeInit ok in " + proc);
            } catch (Throwable t) {
                logInfo("nativeInit failed: " + t);
            }
        } else {
            logInfo("ALL native load attempts failed:" + errs);
        }
    }

    public static void initContext(Context ctx) {
        if (ctx != null) {
            appContext = ctx.getApplicationContext();
            VcamConfig.init(appContext);
            boolean activeNow = videoSessionActive && isMicInjectEnabled() && hasVideoWithAudio();
            updateNativeMicActive(activeNow);
            onLocalMonitorChanged(activeNow && VcamConfig.isPlaySound());
            logInfo("initContext ok, micEnabled=" + isMicInjectEnabled()
                    + " hasVideo=" + hasVideoWithAudio());
        }
    }

    public static void onMicSwitchChanged(boolean enabled) {
        boolean activeNow = videoSessionActive && enabled && hasVideoWithAudio();
        updateNativeMicActive(activeNow);
        onLocalMonitorChanged(activeNow && VcamConfig.isPlaySound());
        logInfo("mic switch -> " + (enabled ? "ON (inject virtual.mp4)" : "OFF (passthrough real mic)"));
        if (!enabled && running) {
            stopLocked();
        }
    }

    public static String baseDir() {
        try {
            if (HookMain.video_path != null && !HookMain.video_path.isEmpty()) {
                return HookMain.video_path;
            }
        } catch (Throwable ignored) {
        }
        return Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/";
    }

    private static ParcelFileDescriptor openProviderPfd(String name) {
        Context ctx = appContext != null ? appContext : VcamConfig.getContext();
        if (ctx != null) {
            try {
                return ctx.getContentResolver().openFileDescriptor(
                        Uri.parse("content://com.example.vcam.out/" + name), "r");
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static boolean isMicInjectEnabled() {
        return VcamConfig.isMicEnabled();
    }

    public static boolean hasVideoWithAudio() {
        return VcamConfig.hasVideo();
    }

    public static void seekToStart() {
        seekToUs(0L);
    }

    public static void seekToUs(long posUs) {
        pendingSeekUs = Math.max(0L, posUs);
        if (running) {
            resetRequested = true;
            resetSeq.incrementAndGet();
        }
    }

    public static synchronized void ensureStarted(int targetRate) {
        ensureStarted(targetRate, 1);
    }

    public static synchronized void ensureStarted(int targetRate, int targetCh) {
        if (!videoSessionActive || !isMicInjectEnabled() || !hasVideoWithAudio()) {
            return;
        }
        if (targetRate <= 0) targetRate = 16000;
        if (targetCh <= 0) targetCh = 1;
        if (running && targetRate == targetSampleRate && targetCh == targetChannels
                && decodeThread != null && decodeThread.isAlive()) {
            return;
        }
        stopInternal(false);
        targetSampleRate = targetRate;
        targetChannels = targetCh;
        running = true;
        resetRequested = false;
        pcmQueue.clear();
        resetSeq.incrementAndGet();
        monitorQueue.clear();
        onLocalMonitorChanged(VcamConfig.isPlaySound() && isMicInjectEnabled() && hasVideoWithAudio());
        decodeThread = new Thread(AudioInjector::decodeLoop, "vcam-mic-decode");
        decodeThread.start();
        PlaybackOverlay.onVideoStarted();
        logInfo("decoder started, target=" + targetRate + "Hz ch=" + targetCh);
    }

    public static synchronized void stopLocked() {
        stopInternal(true);
    }

    private static synchronized void stopInternal(boolean notifyOverlay) {
        running = false;
        if (decodeThread != null) {
            decodeThread.interrupt();
            decodeThread = null;
        }
        pcmQueue.clear();
        stopLocalMonitor();
        resetSeq.incrementAndGet();
        MediaSyncClock.onAudioStopped();
        if (notifyOverlay) {
            PlaybackOverlay.onVideoStopped();
        }
    }

    // ---- JNI entry point for Native AAudio / OpenSL ES / libaudioclient hooks ----

    public static boolean pullPcmForNative(byte[] out, int lenBytes, int sampleRate, int channels, int format, int source) {
        if (source == 3 && isInJavaRead()) {
            return false;
        }
        if (!videoSessionActive || !isMicInjectEnabled() || !hasVideoWithAudio()
                || lenBytes <= 0 || out == null || out.length < lenBytes) {
            return false;
        }
        try {
            ensureStarted(sampleRate, channels);
            if (!videoSessionActive) return false;
            if (format == 2) { // PCM_FLOAT
                int numSamples = lenBytes / 4;
                byte[] pcm16 = new byte[numSamples * 2];
                int nBytes = fillBytesInternal(pcm16, 0, pcm16.length, false);
                if (nBytes <= 0 && !videoSessionActive) return false;
                int validSamples = nBytes / 2;
                FloatBuffer fb = ByteBuffer.wrap(out, 0, lenBytes)
                        .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
                for (int i = 0; i < validSamples; i++) {
                    short s = (short) ((pcm16[i * 2 + 1] << 8) | (pcm16[i * 2] & 0xFF));
                    fb.put(s / 32768.0f);
                }
                for (int i = validSamples; i < numSamples; i++) {
                    fb.put(0.0f);
                }
            } else { // PCM_I16
                int n = fillBytesInternal(out, 0, lenBytes, false);
                if (n <= 0 && !videoSessionActive) return false;
                for (int i = n; i < lenBytes; i++) {
                    out[i] = 0;
                }
            }
            String srcName = source == 1 ? "AAudio" : (source == 2 ? "OpenSLES" : "AudioClient");
            logFirstRead(srcName, sampleRate, channels, lenBytes);
            return true;
        } catch (Throwable t) {
            logInfo("pullPcmForNative error: " + t);
            return false;
        }
    }

    // ---- fill helpers, called from AudioRecord.read hooks ----

    public static int fillBytes(byte[] out, int offset, int len) {
        return fillBytesInternal(out, offset, len, true);
    }

    private static int fillBytesInternal(byte[] out, int offset, int len, boolean allowShortWait) {
        if (len <= 0 || !videoSessionActive) return 0;
        synchronized (fillLock) {
            int curSeq = resetSeq.get();
            if (seenResetSeq != curSeq) {
                currentChunk = null;
                currentPos = 0;
                seenResetSeq = curSeq;
            }
            int filled = 0;
            boolean updatedClock = false;
            int bytesPerSec = Math.max(1, targetSampleRate * targetChannels * 2);

            while (filled < len) {
                if (currentChunk != null && currentPos < currentChunk.data.length) {
                    if (!updatedClock && currentChunk.startPtsUs >= 0) {
                        long offsetUs = (currentPos * 1_000_000L) / bytesPerSec;
                        MediaSyncClock.onAudioPlayed(currentChunk.startPtsUs + offsetUs, currentChunk.epoch);
                        updatedClock = true;
                    }
                    int n = Math.min(len - filled, currentChunk.data.length - currentPos);
                    System.arraycopy(currentChunk.data, currentPos, out, offset + filled, n);
                    if (monitorEnabled && videoSessionActive) {
                        enqueueLocalMonitor(currentChunk.data, currentPos, n, targetSampleRate, targetChannels);
                    }
                    currentPos += n;
                    filled += n;
                    if (currentPos >= currentChunk.data.length) {
                        currentChunk = null;
                        currentPos = 0;
                    }
                    continue;
                }
                PcmChunk chunk;
                if (allowShortWait) {
                    try {
                        chunk = pcmQueue.poll(10, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        break;
                    }
                } else {
                    chunk = pcmQueue.poll();
                }
                if (chunk == null) {
                    for (int i = filled; i < len; i++) {
                        out[offset + i] = 0;
                    }
                    filled = len;
                    break;
                }
                currentChunk = chunk;
                currentPos = 0;
            }
            return filled;
        }
    }

    public static int fillShorts(short[] out, int offset, int lenShorts) {
        byte[] tmp = new byte[lenShorts * 2];
        int nBytes = fillBytes(tmp, 0, tmp.length);
        int nShorts = nBytes / 2;
        for (int i = 0; i < nShorts; i++) {
            int lo = tmp[i * 2] & 0xFF;
            int hi = tmp[i * 2 + 1];
            out[offset + i] = (short) ((hi << 8) | lo);
        }
        return nShorts;
    }

    public static int fillFloats(float[] out, int offset, int lenFloats) {
        byte[] tmp = new byte[lenFloats * 2];
        int nBytes = fillBytes(tmp, 0, tmp.length);
        int nSamples = nBytes / 2;
        for (int i = 0; i < nSamples; i++) {
            int lo = tmp[i * 2] & 0xFF;
            int hi = tmp[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            out[offset + i] = s / 32768.0f;
        }
        return nSamples;
    }

    public static int fillByteBuffer(ByteBuffer buf, int len) {
        byte[] tmp = new byte[len];
        int n = fillBytes(tmp, 0, len);
        int oldPos = buf.position();
        int oldLim = buf.limit();
        if (oldLim < n) {
            buf.limit(Math.min(buf.capacity(), n));
        }
        buf.position(0);
        buf.put(tmp, 0, Math.min(n, buf.remaining()));
        buf.limit(oldLim);
        buf.position(oldPos);
        return n;
    }

    // ---- High-Quality DSP: 24-Tap Blackman-Sinc Polyphase Resampler + Smooth AGC/Limiter ----

    private static final class AudioDsp {
        private static final int TAPS = 24;
        private static final int HALF_TAPS = TAPS / 2;
        private static final int PHASES = 64;

        private int srcRate = 0;
        private int dstRate = 0;
        private int workCh = 0;
        private double step = 1.0;
        private float[][] sincTable = null;

        // History tail of TAPS frames per channel for click-free continuity across buffers
        private float[][] hist = null;
        private double phase = HALF_TAPS - 1;

        // Smooth AGC & fade-in state
        private double env = 0.0;
        private double smoothedGain = 1.0;
        private int fadeRemaining = 0;
        private int fadeTotal = 1;

        void configure(int sRate, int dRate, int channels) {
            if (sRate == srcRate && dRate == dstRate && channels == workCh && sincTable != null) {
                return;
            }
            srcRate = Math.max(1, sRate);
            dstRate = Math.max(1, dRate);
            workCh = Math.max(1, channels);
            step = (double) srcRate / (double) dstRate;
            sincTable = buildSincTable(srcRate, dstRate);
            hist = new float[workCh][TAPS];
            resetState();
        }

        void resetState() {
            if (hist != null) {
                for (float[] chHist : hist) {
                    Arrays.fill(chHist, 0f);
                }
            }
            phase = HALF_TAPS - 1;
            env = 0.0;
            smoothedGain = 1.0;
            // 5ms gentle fade-in prevents DC pops on start/seek
            fadeTotal = Math.max(1, dstRate / 200);
            fadeRemaining = fadeTotal;
        }

        private static float[][] buildSincTable(int sRate, int dRate) {
            double ratio = (double) dRate / (double) sRate;
            double cutoff = ratio < 1.0 ? 0.45 * ratio : 0.45;
            float[][] table = new float[PHASES][TAPS];
            for (int p = 0; p < PHASES; p++) {
                double frac = p / (double) PHASES;
                double sum = 0.0;
                for (int k = 0; k < TAPS; k++) {
                    double x = (k - (HALF_TAPS - 1)) - frac;
                    double sinc = (Math.abs(x) < 1e-9)
                            ? (2.0 * cutoff)
                            : (Math.sin(2.0 * Math.PI * cutoff * x) / (Math.PI * x));
                    double u = (k - frac) / (double) (TAPS - 1);
                    double w = (u < 0.0 || u > 1.0) ? 0.0
                            : (0.42 - 0.5 * Math.cos(2.0 * Math.PI * u)
                               + 0.08 * Math.cos(4.0 * Math.PI * u));
                    double c = sinc * w;
                    table[p][k] = (float) c;
                    sum += c;
                }
                if (sum != 0.0) {
                    float inv = (float) (1.0 / sum);
                    for (int k = 0; k < TAPS; k++) {
                        table[p][k] *= inv;
                    }
                }
            }
            return table;
        }

        byte[] process(byte[] rawPcm, int pcmEnc, int sRate, int sCh, int dRate, int dCh) {
            sCh = Math.max(1, sCh);
            dCh = Math.max(1, dCh);
            float[] interleaved = decodeRawToFloats(rawPcm, pcmEnc);
            int srcFrames = interleaved.length / sCh;
            if (srcFrames <= 0) return new byte[0];

            boolean preserveCh = (sCh == dCh);
            int wCh = preserveCh ? sCh : 1;
            configure(sRate, dRate, wCh);

            // Build [wCh][TAPS + srcFrames] with continuous history prepended
            int totalLen = TAPS + srcFrames;
            float[][] combined = new float[wCh][totalLen];
            for (int ch = 0; ch < wCh; ch++) {
                System.arraycopy(hist[ch], 0, combined[ch], 0, TAPS);
            }

            if (preserveCh) {
                for (int i = 0; i < srcFrames; i++) {
                    for (int ch = 0; ch < wCh; ch++) {
                        combined[ch][TAPS + i] = interleaved[i * sCh + ch];
                    }
                }
            } else if (sCh == 2) {
                // Phase-cancellation-safe stereo->mono downmix
                float peakL = 0f, peakR = 0f, peakMix = 0f;
                for (int i = 0; i < srcFrames; i++) {
                    float l = interleaved[i * 2];
                    float r = interleaved[i * 2 + 1];
                    float m = 0.5f * (l + r);
                    float al = Math.abs(l), ar = Math.abs(r), am = Math.abs(m);
                    if (al > peakL) peakL = al;
                    if (ar > peakR) peakR = ar;
                    if (am > peakMix) peakMix = am;
                    combined[0][TAPS + i] = m;
                }
                float maxSingle = Math.max(peakL, peakR);
                if (maxSingle > 0.008f && peakMix * 2f < maxSingle) {
                    int useCh = (peakL >= peakR) ? 0 : 1;
                    for (int i = 0; i < srcFrames; i++) {
                        combined[0][TAPS + i] = interleaved[i * 2 + useCh];
                    }
                }
            } else {
                float invCh = 1.0f / sCh;
                for (int i = 0; i < srcFrames; i++) {
                    float sum = 0f;
                    for (int ch = 0; ch < sCh; ch++) {
                        sum += interleaved[i * sCh + ch];
                    }
                    combined[0][TAPS + i] = sum * invCh;
                }
            }

            // Compute exact number of output frames available in this buffer
            int maxOut = (int) Math.ceil(srcFrames / step) + 4;
            float[][] resampled = new float[wCh][maxOut];
            int outFrames = 0;

            if (sRate == dRate) {
                // Unity rate: bypass FIR, pass straight through with exact 1:1 count
                for (int i = 0; i < srcFrames; i++) {
                    for (int ch = 0; ch < wCh; ch++) {
                        resampled[ch][i] = combined[ch][TAPS + i];
                    }
                }
                outFrames = srcFrames;
            } else {
                while (true) {
                    int iPos = (int) phase;
                    int base = iPos - (HALF_TAPS - 1);
                    if (base + TAPS > totalLen) break;
                    if (base < 0) {
                        phase += step;
                        continue;
                    }
                    int pIdx = (int) ((phase - iPos) * PHASES);
                    if (pIdx < 0) pIdx = 0;
                    if (pIdx >= PHASES) pIdx = PHASES - 1;
                    float[] coeffs = sincTable[pIdx];

                    for (int ch = 0; ch < wCh; ch++) {
                        float[] src = combined[ch];
                        float acc = 0f;
                        for (int k = 0; k < TAPS; k++) {
                            acc += src[base + k] * coeffs[k];
                        }
                        resampled[ch][outFrames] = acc;
                    }
                    outFrames++;
                    phase += step;
                }
                phase -= srcFrames;
            }

            // Save last TAPS frames into history for the next buffer
            for (int ch = 0; ch < wCh; ch++) {
                System.arraycopy(combined[ch], totalLen - TAPS, hist[ch], 0, TAPS);
            }

            if (outFrames <= 0) return new byte[0];

            // Smooth AGC + soft limiter + fade-in -> interleaved PCM16 little-endian
            double attackCoeff = 1.0 - Math.exp(-1.0 / (0.010 * dRate));  // ~10ms attack
            double releaseCoeff = 1.0 - Math.exp(-1.0 / (0.450 * dRate)); // ~450ms release
            double gainSmooth = 1.0 - Math.exp(-1.0 / (0.050 * dRate));   // ~50ms gain slew

            byte[] out = new byte[outFrames * dCh * 2];
            for (int i = 0; i < outFrames; i++) {
                float framePeak = 0f;
                for (int ch = 0; ch < wCh; ch++) {
                    float a = Math.abs(resampled[ch][i]);
                    if (a > framePeak) framePeak = a;
                }
                double coeff = (framePeak > env) ? attackCoeff : releaseCoeff;
                env += coeff * (framePeak - env);

                // Target comfortable speech peak ~0.50 (-6 dBFS); noise-gated below 0.003 so silence stays clean
                double desiredGain = 1.0;
                if (env > 0.003) {
                    if (env < 0.28) {
                        desiredGain = Math.min(2.5, 0.45 / env);
                    } else if (env > 0.85) {
                        desiredGain = 0.85 / env;
                    }
                }
                smoothedGain += gainSmooth * (desiredGain - smoothedGain);

                double fadeMul = 1.0;
                if (fadeRemaining > 0) {
                    fadeMul = (double) (fadeTotal - fadeRemaining) / (double) fadeTotal;
                    fadeRemaining--;
                }
                double totalGain = smoothedGain * fadeMul;

                for (int ch = 0; ch < dCh; ch++) {
                    int sChIdx = preserveCh ? ch : 0;
                    double x = resampled[sChIdx][i] * totalGain;
                    // Soft-knee saturation above 0.85 prevents harsh digital clipping
                    double ax = Math.abs(x);
                    if (ax > 0.85) {
                        double excess = ax - 0.85;
                        double limited = 0.85 + 0.14 * Math.tanh(excess / 0.14);
                        x = (x >= 0.0) ? limited : -limited;
                    }
                    int sample = (int) Math.round(x * 32767.0);
                    if (sample > 32767) sample = 32767;
                    if (sample < -32768) sample = -32768;
                    int outIdx = (i * dCh + ch) * 2;
                    out[outIdx] = (byte) (sample & 0xFF);
                    out[outIdx + 1] = (byte) ((sample >> 8) & 0xFF);
                }
            }
            return out;
        }
    }

    private static float[] decodeRawToFloats(byte[] pcm, int pcmEnc) {
        if (pcmEnc == AudioFormat.ENCODING_PCM_FLOAT) {
            int n = pcm.length / 4;
            float[] out = new float[n];
            ByteBuffer bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                float f = bb.getFloat();
                if (f > 1.0f) f = 1.0f;
                if (f < -1.0f) f = -1.0f;
                out[i] = f;
            }
            return out;
        } else if (pcmEnc == AudioFormat.ENCODING_PCM_8BIT) {
            float[] out = new float[pcm.length];
            for (int i = 0; i < pcm.length; i++) {
                out[i] = ((pcm[i] & 0xFF) - 128) / 128.0f;
            }
            return out;
        } else if (pcmEnc == 22) { // AudioFormat.ENCODING_PCM_32BIT
            int n = pcm.length / 4;
            float[] out = new float[n];
            ByteBuffer bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                out[i] = bb.getInt() / 2147483648.0f;
            }
            return out;
        } else { // ENCODING_PCM_16BIT
            int n = pcm.length / 2;
            float[] out = new float[n];
            for (int i = 0; i < n; i++) {
                int lo = pcm[i * 2] & 0xFF;
                int hi = pcm[i * 2 + 1];
                short s = (short) ((hi << 8) | lo);
                out[i] = s / 32768.0f;
            }
            return out;
        }
    }

    // ---- Decode Loop (seamless flush-based looping + A/V sync) ----

    private static void decodeLoop() {
        AudioDsp dsp = new AudioDsp();
        int loopEpoch = MediaSyncClock.getAudioEpoch();

        while (running) {
            MediaExtractor extractor = null;
            MediaCodec decoder = null;
            ParcelFileDescriptor pfd = null;
            try {
                extractor = new MediaExtractor();
                pfd = openProviderPfd("virtual.mp4");
                if (pfd != null) {
                    extractor.setDataSource(pfd.getFileDescriptor());
                } else {
                    File local = new File(baseDir() + "virtual.mp4");
                    if (!local.exists()) {
                        local = new File(Environment.getExternalStorageDirectory().getPath()
                                + "/DCIM/Camera1/virtual.mp4");
                    }
                    extractor.setDataSource(local.getAbsolutePath());
                }

                int audioTrack = -1;
                MediaFormat format = null;
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat f = extractor.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) {
                        audioTrack = i;
                        format = f;
                        break;
                    }
                }
                if (audioTrack < 0 || format == null) {
                    logInfo("no audio track in virtual.mp4");
                    Thread.sleep(1000);
                    continue;
                }
                sourceSampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                        ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
                sourceChannels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                        ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
                sourcePcmEncoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    MediaSyncClock.setDurationUs(format.getLong(MediaFormat.KEY_DURATION));
                }
                String mime = format.getString(MediaFormat.KEY_MIME);
                logInfo("audio track: " + mime + " " + sourceSampleRate
                        + "Hz ch=" + sourceChannels + " -> " + targetSampleRate + "Hz ch=" + targetChannels);

                extractor.selectTrack(audioTrack);
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();

                // Align initial audio start position:
                // 1) If playback already reached EOF on the current video session, stay silent until seek/reopen.
                // 2) Else if video is actively running, snap to live video PTS for lip-sync.
                // 3) Else if "继续上次进度播放" is ON, resume from saved progress.
                long skipUntilUs = -1L;
                boolean startCompleted = MediaSyncClock.isPlaybackCompleted();
                if (!startCompleted) {
                    long reqSeekUs = pendingSeekUs;
                    pendingSeekUs = 0L;
                    long recentVidUs = MediaSyncClock.getRecentVideoPtsUs();
                    long initialTargetUs = 0L;
                    if (recentVidUs > 150_000L) {
                        initialTargetUs = recentVidUs + 30_000L;
                    } else if (reqSeekUs > 150_000L) {
                        initialTargetUs = reqSeekUs;
                    } else if (VcamConfig.isResumeProgress()) {
                        long savedUs = MediaSyncClock.getResumeStartUs();
                        if (savedUs > 150_000L) {
                            initialTargetUs = savedUs;
                        }
                    }
                    if (initialTargetUs > 150_000L) {
                        extractor.seekTo(initialTargetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                        skipUntilUs = initialTargetUs;
                        logInfo("sync audio start to " + (initialTargetUs / 1000) + "ms");
                    }
                }

                dsp.resetState();
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inputEOS = startCompleted;
                boolean outputEOS = startCompleted;
                int bytesPerSec = Math.max(1, targetSampleRate * targetChannels * 2);
                int chunkBytes = Math.max(320, (targetSampleRate / 100) * 2 * targetChannels);

                // Keep extractor + decoder open across loops (instant flush, zero dropout!)
                while (running) {
                    if (resetRequested) {
                        long targetSeekUs = pendingSeekUs;
                        pendingSeekUs = 0L;
                        resetRequested = false;
                        pcmQueue.clear();
                        resetSeq.incrementAndGet();
                        MediaSyncClock.clearPlaybackCompleted();
                        if (targetSeekUs > 150_000L) {
                            extractor.seekTo(targetSeekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                            skipUntilUs = targetSeekUs;
                        } else {
                            extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                            skipUntilUs = -1L;
                        }
                        decoder.flush();
                        dsp.resetState();
                        loopEpoch++;
                        inputEOS = false;
                        outputEOS = false;
                    }

                    if (outputEOS) {
                        // Already finished playing; idle silently until a new session calls seekToUs()
                        Thread.sleep(100);
                        continue;
                    }

                    if (!inputEOS) {
                        int inId = decoder.dequeueInputBuffer(10000);
                        if (inId >= 0) {
                            ByteBuffer inBuf = decoder.getInputBuffer(inId);
                            int size = extractor.readSampleData(inBuf, 0);
                            if (size < 0) {
                                decoder.queueInputBuffer(inId, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputEOS = true;
                            } else {
                                decoder.queueInputBuffer(inId, 0, size,
                                        extractor.getSampleTime(), 0);
                                extractor.advance();
                            }
                        }
                    }

                    int outId = decoder.dequeueOutputBuffer(info, 10000);
                    if (outId == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat outFmt = decoder.getOutputFormat();
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sourceSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            sourceChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            sourcePcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        }
                    } else if (outId >= 0) {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEOS = true;
                        }
                        if (info.size > 0) {
                            long framePtsUs = Math.max(0L, info.presentationTimeUs);
                            if (skipUntilUs > 0 && framePtsUs + 25_000L < skipUntilUs) {
                                // Fast-skip frames before target sync point
                                decoder.releaseOutputBuffer(outId, false);
                                continue;
                            }
                            skipUntilUs = -1L;

                            ByteBuffer outBuf = decoder.getOutputBuffer(outId);
                            byte[] pcm = new byte[info.size];
                            int oldPos = outBuf.position();
                            int oldLim = outBuf.limit();
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            outBuf.get(pcm);
                            outBuf.position(oldPos);
                            outBuf.limit(oldLim);

                            byte[] resampled = dsp.process(pcm, sourcePcmEncoding, sourceSampleRate,
                                    sourceChannels, targetSampleRate, targetChannels);
                            if (resampled.length > 0) {
                                for (int off = 0; off < resampled.length && running; off += chunkBytes) {
                                    if (resetRequested) break;
                                    int n = Math.min(chunkBytes, resampled.length - off);
                                    byte[] c = new byte[n];
                                    System.arraycopy(resampled, off, c, 0, n);
                                    long chunkPtsUs = framePtsUs + (off * 1_000_000L) / bytesPerSec;
                                    pcmQueue.put(new PcmChunk(c, chunkPtsUs, loopEpoch));
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outId, false);

                        if (outputEOS && running) {
                            // Do NOT loop: wait for queued PCM chunks to finish playing, then stay silent
                            while (running && !resetRequested && !pcmQueue.isEmpty()) {
                                Thread.sleep(20);
                            }
                            if (running && !resetRequested) {
                                pauseLocalMonitorNow();
                                MediaSyncClock.onAudioStopped();
                                if (MediaSyncClock.getRecentVideoPtsUs() < 0L) {
                                    MediaSyncClock.onPlaybackCompleted();
                                }
                                logInfo("audio playback reached end (no loop)");
                            }
                        }
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                logInfo("decode error: " + t);
                try { Thread.sleep(500); } catch (InterruptedException ignored) { break; }
            } finally {
                try { if (decoder != null) { decoder.stop(); decoder.release(); } } catch (Throwable ignored) {}
                try { if (extractor != null) extractor.release(); } catch (Throwable ignored) {}
                try { if (pfd != null) pfd.close(); } catch (Throwable ignored) {}
            }
        }
    }

    public static void logFirstRead(String path, int sampleRate, int channels, int readBytes) {
        if (!loggedFirstRead) {
            loggedFirstRead = true;
            logInfo("mic injected via " + path + ", sampleRate=" + sampleRate
                    + " ch=" + channels + " firstReadBytes=" + readBytes);
        }
    }
}
