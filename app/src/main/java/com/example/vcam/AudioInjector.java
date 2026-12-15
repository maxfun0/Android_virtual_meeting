package com.example.vcam;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XposedBridge;

/**
 * Mic injection for android_virtual_cam
 * (Native AAudio + OpenSL ES + libaudioclient AudioRecord::read + Java AudioRecord).
 */
public class AudioInjector {

    private static final String TAG = "VCAM_MIC";

    private static final LinkedBlockingQueue<byte[]> pcmQueue =
            new LinkedBlockingQueue<>(64);

    private static final AtomicBoolean nativeLoaded = new AtomicBoolean(false);
    private static final AtomicInteger resetSeq = new AtomicInteger(0);
    private static final Object fillLock = new Object();

    private static final ThreadLocal<Integer> javaReadDepth = new ThreadLocal<>();

    private static volatile Context appContext = null;
    private static volatile Thread decodeThread = null;
    private static volatile boolean running = false;
    private static volatile boolean resetRequested = false;

    private static volatile int targetSampleRate = 16000;
    private static volatile int targetChannels = 1;
    private static volatile int sourceSampleRate = 44100;
    private static volatile int sourceChannels = 2;
    private static volatile int sourcePcmEncoding = AudioFormat.ENCODING_PCM_16BIT;

    // Diagnostics (read by native stats logger)
    private static final AtomicInteger statRawDecPeak = new AtomicInteger(0);
    private static final AtomicInteger statUnderrun = new AtomicInteger(0);

    // Guarded by fillLock
    private static byte[] leftover = null;
    private static int leftoverPos = 0;
    private static int seenResetSeq = 0;

    private static volatile boolean loggedFirstRead = false;
    private static volatile boolean loggedSkipOnce = false;
    private static volatile long lastEnabledCheck = 0;
    private static volatile boolean lastEnabled = false;
    private static volatile long lastVideoCheck = 0;
    private static volatile boolean lastVideoExists = false;

    public static native void nativeInit();

    public static void logInfo(String msg) {
        Log.e(TAG, msg);
        try {
            XposedBridge.log("[VCAM][mic] " + msg);
        } catch (Throwable ignored) {
        }
    }

    public static void logFromNative(String msg) {
        Log.e("VCAM_NATIVE", msg);
        try {
            XposedBridge.log("[VCAM][native] " + msg);
        } catch (Throwable ignored) {
        }
    }

    public static int consumeRawDecPeak() {
        return statRawDecPeak.getAndSet(0);
    }

    public static int consumeUnderrunCount() {
        return statUnderrun.getAndSet(0);
    }

    public static int getSourcePcmEncoding() {
        return sourcePcmEncoding;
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
        logInfo("loadNativeOnce proc=" + proc + " modulePath=" + modulePath);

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
                logInfo("loaded native via System.loadLibrary");
                loaded = true;
            } catch (Throwable t) {
                errs.append(" [loadLibrary: ").append(t).append("]");
            }
        }

        if (loaded) {
            try {
                nativeInit();
                logInfo("nativeInit() completed in proc=" + proc);
            } catch (Throwable t) {
                logInfo("nativeInit() failed: " + t);
            }
        } else {
            logInfo("ALL native load attempts failed:" + errs);
        }
    }

    public static void initContext(Context ctx) {
        if (ctx != null) {
            appContext = ctx.getApplicationContext();
            lastEnabledCheck = 0;
            lastVideoCheck = 0;
            loggedSkipOnce = false;
            logInfo("initContext ok, micEnabled=" + isMicInjectEnabled()
                    + " hasVideo=" + hasVideoWithAudio());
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
        if (appContext != null) {
            try {
                return appContext.getContentResolver().openFileDescriptor(
                        Uri.parse("content://com.example.vcam.out/" + name), "r");
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean providerFileExists(String name) {
        ParcelFileDescriptor pfd = openProviderPfd(name);
        if (pfd != null) {
            try { pfd.close(); } catch (Throwable ignored) {}
            return true;
        }
        return false;
    }

    public static boolean isMicInjectEnabled() {
        long now = System.currentTimeMillis();
        if (now - lastEnabledCheck < 500) return lastEnabled;
        lastEnabledCheck = now;
        try {
            if (providerFileExists("disable.jpg")
                    || new File(Environment.getExternalStorageDirectory().getPath()
                            + "/DCIM/Camera1/disable.jpg").exists()) {
                lastEnabled = false;
                return false;
            }
            if (providerFileExists("mic-audio.jpg")) {
                lastEnabled = true;
                return true;
            }
            File f1 = new File(baseDir() + "mic-audio.jpg");
            File f2 = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/mic-audio.jpg");
            lastEnabled = f1.exists() || f2.exists();
            return lastEnabled;
        } catch (Throwable t) {
            lastEnabled = false;
            return false;
        }
    }

    public static boolean hasVideoWithAudio() {
        long now = System.currentTimeMillis();
        if (now - lastVideoCheck < 500) return lastVideoExists;
        lastVideoCheck = now;
        try {
            if (providerFileExists("virtual.mp4")) {
                lastVideoExists = true;
                return true;
            }
            if (new File(baseDir() + "virtual.mp4").exists()) {
                lastVideoExists = true;
                return true;
            }
            if (new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/virtual.mp4").exists()) {
                lastVideoExists = true;
                return true;
            }
        } catch (Throwable ignored) {
        }
        lastVideoExists = false;
        return false;
    }

    public static void seekToStart() {
        if (running) {
            resetRequested = true;
            resetSeq.incrementAndGet();
        }
    }

    public static synchronized void ensureStarted(int targetRate) {
        ensureStarted(targetRate, 1);
    }

    public static synchronized void ensureStarted(int targetRate, int targetCh) {
        if (targetRate <= 0) targetRate = 16000;
        if (targetCh <= 0) targetCh = 1;
        if (running && targetRate == targetSampleRate && targetCh == targetChannels
                && decodeThread != null && decodeThread.isAlive()) {
            return;
        }
        stopLocked();
        targetSampleRate = targetRate;
        targetChannels = targetCh;
        running = true;
        resetRequested = false;
        pcmQueue.clear();
        resetSeq.incrementAndGet();
        decodeThread = new Thread(AudioInjector::decodeLoop, "vcam-mic-decode");
        decodeThread.start();
        logInfo("decoder started, target=" + targetRate + "Hz ch=" + targetCh);
    }

    public static synchronized void stopLocked() {
        running = false;
        if (decodeThread != null) {
            decodeThread.interrupt();
            decodeThread = null;
        }
        pcmQueue.clear();
        resetSeq.incrementAndGet();
    }

    // ---- JNI entry point for Native AAudio / OpenSL ES / libaudioclient hooks ----

    public static boolean pullPcmForNative(byte[] out, int lenBytes, int sampleRate, int channels, int format, int source) {
        if (source == 3 && isInJavaRead()) {
            return false;
        }
        boolean enabled = isMicInjectEnabled();
        boolean hasVid = hasVideoWithAudio();
        if (!enabled || !hasVid || lenBytes <= 0 || out == null || out.length < lenBytes) {
            if (!loggedSkipOnce) {
                loggedSkipOnce = true;
                logInfo("pullPcm skipped: src=" + source + " enabled=" + enabled
                        + " hasVideo=" + hasVid + " ctxNull=" + (appContext == null)
                        + " baseDir=" + baseDir());
            }
            return false;
        }
        try {
            ensureStarted(sampleRate, channels);
            if (format == 2) { // PCM_FLOAT
                int numSamples = lenBytes / 4;
                byte[] pcm16 = new byte[numSamples * 2];
                int nBytes = fillBytesInternal(pcm16, 0, pcm16.length, false);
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
        if (len <= 0) return 0;
        synchronized (fillLock) {
            int curSeq = resetSeq.get();
            if (seenResetSeq != curSeq) {
                leftover = null;
                leftoverPos = 0;
                seenResetSeq = curSeq;
            }
            int filled = 0;
            while (filled < len) {
                if (leftover != null && leftoverPos < leftover.length) {
                    int n = Math.min(len - filled, leftover.length - leftoverPos);
                    System.arraycopy(leftover, leftoverPos, out, offset + filled, n);
                    leftoverPos += n;
                    filled += n;
                    if (leftoverPos >= leftover.length) {
                        leftover = null;
                        leftoverPos = 0;
                    }
                    continue;
                }
                byte[] chunk;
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
                    statUnderrun.incrementAndGet();
                    for (int i = filled; i < len; i++) {
                        out[offset + i] = 0;
                    }
                    filled = len;
                    break;
                }
                leftover = chunk;
                leftoverPos = 0;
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

    // ---- decode ----

    private static void updateRawDecPeak(int peak) {
        while (true) {
            int cur = statRawDecPeak.get();
            if (peak <= cur) return;
            if (statRawDecPeak.compareAndSet(cur, peak)) return;
        }
    }

    private static short[] decodeRawToShorts(byte[] pcm, int pcmEnc) {
        if (pcmEnc == AudioFormat.ENCODING_PCM_FLOAT) {
            int n = pcm.length / 4;
            short[] s = new short[n];
            ByteBuffer bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                float f = bb.getFloat();
                if (f > 1.0f) f = 1.0f;
                if (f < -1.0f) f = -1.0f;
                s[i] = (short) (f * 32767.0f);
            }
            return s;
        } else if (pcmEnc == AudioFormat.ENCODING_PCM_8BIT) {
            short[] s = new short[pcm.length];
            for (int i = 0; i < pcm.length; i++) {
                int u = pcm[i] & 0xFF;
                s[i] = (short) ((u - 128) << 8);
            }
            return s;
        } else if (pcmEnc == 22) { // AudioFormat.ENCODING_PCM_32BIT (API 31+)
            int n = pcm.length / 4;
            short[] s = new short[n];
            ByteBuffer bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                s[i] = (short) (bb.getInt() >> 16);
            }
            return s;
        } else { // ENCODING_PCM_16BIT
            int n = pcm.length / 2;
            short[] s = new short[n];
            for (int i = 0; i < n; i++) {
                int lo = pcm[i * 2] & 0xFF;
                int hi = pcm[i * 2 + 1];
                s[i] = (short) ((hi << 8) | lo);
            }
            return s;
        }
    }

    private static void decodeLoop() {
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
                        local = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/virtual.mp4");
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
                    logInfo("no audio track in virtual.mp4, filling silence");
                    Thread.sleep(1000);
                    continue;
                }
                sourceSampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                        ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
                sourceChannels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                        ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
                sourcePcmEncoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                String mime = format.getString(MediaFormat.KEY_MIME);
                logInfo("audio track: " + mime + " " + sourceSampleRate
                        + "Hz ch=" + sourceChannels + " enc=" + sourcePcmEncoding
                        + " -> " + targetSampleRate + "Hz ch=" + targetChannels);

                extractor.selectTrack(audioTrack);
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();

                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inputEOS = false;
                boolean outputEOS = false;

                while (running && !outputEOS) {
                    if (resetRequested) {
                        resetRequested = false;
                        pcmQueue.clear();
                        resetSeq.incrementAndGet();
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        decoder.flush();
                        inputEOS = false;
                        outputEOS = false;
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
                        logInfo("output format changed: " + sourceSampleRate + "Hz ch="
                                + sourceChannels + " enc=" + sourcePcmEncoding);
                    } else if (outId >= 0) {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEOS = true;
                        }
                        if (info.size > 0) {
                            ByteBuffer outBuf = decoder.getOutputBuffer(outId);
                            byte[] pcm = new byte[info.size];
                            int oldPos = outBuf.position();
                            int oldLim = outBuf.limit();
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            outBuf.get(pcm);
                            outBuf.position(oldPos);
                            outBuf.limit(oldLim);

                            byte[] resampled = resampleToPcm16(pcm, sourcePcmEncoding, sourceSampleRate,
                                    sourceChannels, targetSampleRate, targetChannels);
                            if (resampled.length > 0) {
                                int chunkBytes = Math.max(320, (targetSampleRate / 100) * 2 * targetChannels);
                                for (int off = 0; off < resampled.length && running; off += chunkBytes) {
                                    if (resetRequested) break;
                                    int n = Math.min(chunkBytes, resampled.length - off);
                                    byte[] c = new byte[n];
                                    System.arraycopy(resampled, off, c, 0, n);
                                    pcmQueue.put(c);
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outId, false);
                    }
                }
                if (running) {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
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

    private static byte[] resampleToPcm16(byte[] pcm, int pcmEnc, int srcRate, int srcCh, int dstRate, int dstCh) {
        srcCh = Math.max(1, srcCh);
        dstCh = Math.max(1, dstCh);
        short[] interleaved = decodeRawToShorts(pcm, pcmEnc);
        int srcFrames = interleaved.length / srcCh;
        if (srcFrames <= 0) return new byte[0];

        int rawPeak = 0;
        for (int i = 0; i < interleaved.length; i++) {
            int a = Math.abs((int) interleaved[i]);
            if (a > rawPeak) rawPeak = a;
        }
        updateRawDecPeak(rawPeak);

        boolean preserveChannels = (srcCh == dstCh);
        int workCh = preserveChannels ? srcCh : 1;
        short[][] srcSamples = new short[workCh][srcFrames];

        if (preserveChannels) {
            for (int i = 0; i < srcFrames; i++) {
                for (int ch = 0; ch < srcCh; ch++) {
                    srcSamples[ch][i] = interleaved[i * srcCh + ch];
                }
            }
        } else if (srcCh == 2) {
            // Guard against inverted-phase stereo where (L + R)/2 cancels to 0
            int peakL = 0, peakR = 0, peakMix = 0;
            for (int i = 0; i < srcFrames; i++) {
                int l = interleaved[i * 2];
                int r = interleaved[i * 2 + 1];
                int m = (l + r) / 2;
                int al = Math.abs(l), ar = Math.abs(r), am = Math.abs(m);
                if (al > peakL) peakL = al;
                if (ar > peakR) peakR = ar;
                if (am > peakMix) peakMix = am;
                srcSamples[0][i] = (short) m;
            }
            int maxSingle = Math.max(peakL, peakR);
            if (maxSingle > 200 && peakMix * 2 < maxSingle) {
                int useCh = (peakL >= peakR) ? 0 : 1;
                for (int i = 0; i < srcFrames; i++) {
                    srcSamples[0][i] = interleaved[i * 2 + useCh];
                }
            }
        } else {
            for (int i = 0; i < srcFrames; i++) {
                int sum = 0;
                for (int ch = 0; ch < srcCh; ch++) {
                    sum += interleaved[i * srcCh + ch];
                }
                srcSamples[0][i] = (short) (sum / srcCh);
            }
        }

        // Gentle boost only if audio is non-silent (>100) yet quiet (<5000) so RTC VAD does not drop it
        double gain = 1.0;
        if (rawPeak > 100 && rawPeak < 5000) {
            gain = Math.min(3.0, 9000.0 / rawPeak);
        }

        double step = (double) srcRate / (double) dstRate;
        int dstFrames = (srcRate == dstRate) ? srcFrames : (int) (srcFrames / step);
        if (dstFrames <= 0) return new byte[0];

        boolean downsample = (srcRate > dstRate * 1.5);
        byte[] out = new byte[dstFrames * 2 * dstCh];
        for (int i = 0; i < dstFrames; i++) {
            double pos = i * step;
            int p0 = (int) pos;
            int p1 = Math.min(p0 + 1, srcFrames - 1);
            double frac = pos - p0;

            for (int ch = 0; ch < dstCh; ch++) {
                int sCh = preserveChannels ? ch : 0;
                double val;
                if (srcRate == dstRate) {
                    val = srcSamples[sCh][i];
                } else if (downsample) {
                    // 3-tap low-pass around pos to prevent aliasing when downsampling 44.1k/48k -> 16k
                    int pm = Math.max(0, p0 - 1);
                    double center = srcSamples[sCh][p0] * (1.0 - frac) + srcSamples[sCh][p1] * frac;
                    val = 0.25 * srcSamples[sCh][pm] + 0.5 * center + 0.25 * srcSamples[sCh][p1];
                } else {
                    val = srcSamples[sCh][p0] * (1.0 - frac) + srcSamples[sCh][p1] * frac;
                }
                int v = (int) (val * gain);
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                int outIdx = (i * dstCh + ch) * 2;
                out[outIdx] = (byte) (v & 0xFF);
                out[outIdx + 1] = (byte) ((v >> 8) & 0xFF);
            }
        }
        return out;
    }

    public static void logFirstRead(String path, int sampleRate, int channels, int readBytes) {
        if (!loggedFirstRead) {
            loggedFirstRead = true;
            logInfo("mic injected via " + path + ", sampleRate=" + sampleRate
                    + " ch=" + channels + " firstReadBytes=" + readBytes);
        }
    }
}
