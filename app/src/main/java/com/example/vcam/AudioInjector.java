package com.example.vcam;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Environment;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import de.robv.android.xposed.XposedBridge;

/**
 * Mic injection for android_virtual_cam.
 *
 * Idea: Tencent Meeting (and most RTC apps) capture mic via
 * android.media.AudioRecord.read(...). This class hooks that path
 * (see HookMain.hookAudioRecord) and feeds PCM decoded from
 * virtual.mp4's audio track instead of the real microphone.
 *
 * Control file (same folder as virtual.mp4):
 *   mic-audio.jpg  in /DCIM/Camera1/  (or the app-private Camera1/ dir)
 *   - create it  -> inject video audio into mic
 *   - delete it  -> real mic again
 *
 * IMPORTANT: do NOT enable no-silent.jpg at the same time.
 * no-silent.jpg makes MediaPlayer play the video sound out loud
 * through the speaker. With mic injection you want the speaker
 * silent (default), otherwise you get echo / double sound.
 * Just create mic-audio.jpg, leave no-silent.jpg OFF.
 *
 * If Tencent Meeting does not call AudioRecord.read() at all
 * (it uses native AAudio / OpenSL ES / libwebrtc directly),
 * this Java hook will log nothing and do nothing. Check the
 * Xposed log for "[VCAM][mic]" - if you never see
 * "AudioRecord.read hooked", it is native capture and a
 * Java hook alone cannot fix it.
 */
public class AudioInjector {

    private static final String TAG = "[VCAM][mic]";

    // Decoded PCM queue. Each element is a chunk of 16-bit PCM,
    // mono, at targetSampleRate, little-endian.
    private static final LinkedBlockingQueue<byte[]> pcmQueue =
            new LinkedBlockingQueue<>(64);

    private static volatile Thread decodeThread = null;
    private static volatile boolean running = false;
    private static volatile int targetSampleRate = 16000;
    private static volatile int sourceSampleRate = 44100;
    private static volatile int sourceChannels = 2;

    // leftover bytes from the last queue chunk, for fill()
    private static byte[] leftover = null;
    private static int leftoverPos = 0;

    private static volatile boolean loggedFirstRead = false;
    private static volatile long lastEnabledCheck = 0;
    private static volatile boolean lastEnabled = false;

    public static String baseDir() {
        // HookMain.video_path is set in Instrumentation hook,
        // it may be the private dir for apps without storage perm.
        try {
            if (HookMain.video_path != null && !HookMain.video_path.isEmpty()) {
                return HookMain.video_path;
            }
        } catch (Throwable ignored) {
        }
        return Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/";
    }

    public static boolean isMicInjectEnabled() {
        long now = System.currentTimeMillis();
        // cache for 500ms, file.exists() on every read() is wasteful
        if (now - lastEnabledCheck < 500) return lastEnabled;
        lastEnabledCheck = now;
        try {
            File disable = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/disable.jpg");
            if (disable.exists()) {
                lastEnabled = false;
                return false;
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
        try {
            return new File(baseDir() + "virtual.mp4").exists();
        } catch (Throwable t) {
            return false;
        }
    }

    public static synchronized void ensureStarted(int targetRate) {
        if (targetRate <= 0) targetRate = 16000;
        if (running && targetRate == targetSampleRate && decodeThread != null && decodeThread.isAlive()) {
            return;
        }
        stopLocked();
        targetSampleRate = targetRate;
        running = true;
        pcmQueue.clear();
        leftover = null;
        leftoverPos = 0;
        decodeThread = new Thread(new Runnable() {
            @Override
            public void run() {
                decodeLoop();
            }
        }, "vcam-mic-decode");
        decodeThread.start();
        XposedBridge.log(TAG + " started, target=" + targetRate + "Hz, video=" + baseDir() + "virtual.mp4");
    }

    public static synchronized void stopLocked() {
        running = false;
        if (decodeThread != null) {
            decodeThread.interrupt();
            decodeThread = null;
        }
        pcmQueue.clear();
    }

    // ---- fill helpers, called from AudioRecord.read hooks ----

    /** Fill out[offset..offset+len) with injected PCM. Returns len, or -1 if not running. */
    public static int fillBytes(byte[] out, int offset, int len) {
        if (len <= 0) return 0;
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
            try {
                chunk = pcmQueue.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (chunk == null) {
                // decoder stalled / no audio track: fill silence so
                // the caller does not block forever
                if (!running) break;
                int n = Math.min(len - filled, 1024);
                for (int i = 0; i < n; i++) out[offset + filled + i] = 0;
                filled += n;
                continue;
            }
            leftover = chunk;
            leftoverPos = 0;
        }
        return filled;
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

    public static int fillByteBuffer(ByteBuffer buf, int len) {
        byte[] tmp = new byte[len];
        int n = fillBytes(tmp, 0, len);
        int oldPos = buf.position();
        buf.put(tmp, 0, n);
        // keep position semantics of AudioRecord.read(ByteBuffer):
        // caller expects position advanced by n, which put() does.
        // No need to restore oldPos.
        return n;
    }

    // ---- decode ----

    private static void decodeLoop() {
        while (running) {
            MediaExtractor extractor = null;
            MediaCodec decoder = null;
            try {
                String path = baseDir() + "virtual.mp4";
                extractor = new MediaExtractor();
                extractor.setDataSource(path);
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
                    XposedBridge.log(TAG + " no audio track in virtual.mp4, filling silence");
                    // no audio track: just sleep and loop, fillBytes will emit silence
                    Thread.sleep(1000);
                    continue;
                }
                sourceSampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                        ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
                sourceChannels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                        ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
                String mime = format.getString(MediaFormat.KEY_MIME);
                XposedBridge.log(TAG + " audio track: " + mime + " " + sourceSampleRate
                        + "Hz ch=" + sourceChannels + " -> " + targetSampleRate + "Hz mono");

                extractor.selectTrack(audioTrack);
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();

                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inputEOS = false;
                boolean outputEOS = false;

                // resampler state
                double srcPos = 0;
                short[] prevMono = new short[0];

                while (running && !outputEOS) {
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
                    if (outId >= 0) {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEOS = true;
                        }
                        if (info.size > 0) {
                            ByteBuffer outBuf = decoder.getOutputBuffer(outId);
                            // copy PCM16
                            byte[] pcm = new byte[info.size];
                            int oldPos = outBuf.position();
                            int oldLim = outBuf.limit();
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            outBuf.get(pcm);
                            outBuf.position(oldPos);
                            outBuf.limit(oldLim);

                            byte[] resampled = resampleToMono16(pcm, sourceSampleRate,
                                    sourceChannels, targetSampleRate);
                            if (resampled.length > 0) {
                                // split into ~10ms chunks (targetRate/100 * 2 bytes)
                                int chunkBytes = Math.max(320, (targetSampleRate / 100) * 2);
                                for (int off = 0; off < resampled.length && running; off += chunkBytes) {
                                    int n = Math.min(chunkBytes, resampled.length - off);
                                    byte[] c = new byte[n];
                                    System.arraycopy(resampled, off, c, 0, n);
                                    // block if queue full - this paces decoding
                                    pcmQueue.put(c);
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outId, false);
                    }
                }
                // loop the file
                if (running) {
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                    // outer while will re-open extractor and start again
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                XposedBridge.log(TAG + " decode error: " + t);
                try { Thread.sleep(500); } catch (InterruptedException ignored) { break; }
            } finally {
                try { if (decoder != null) { decoder.stop(); decoder.release(); } } catch (Throwable ignored) {}
                try { if (extractor != null) extractor.release(); } catch (Throwable ignored) {}
            }
        }
    }

    /** PCM16 interleaved -> mono PCM16 at targetRate, linear interpolation. */
    private static byte[] resampleToMono16(byte[] pcm, int srcRate, int srcCh, int dstRate) {
        int srcFrames = pcm.length / 2 / Math.max(1, srcCh);
        if (srcFrames <= 0) return new byte[0];
        // mono first
        short[] mono = new short[srcFrames];
        for (int i = 0; i < srcFrames; i++) {
            int sum = 0;
            for (int ch = 0; ch < srcCh; ch++) {
                int idx = (i * srcCh + ch) * 2;
                int lo = pcm[idx] & 0xFF;
                int hi = pcm[idx + 1];
                sum += (short) ((hi << 8) | lo);
            }
            mono[i] = (short) (sum / Math.max(1, srcCh));
        }
        if (srcRate == dstRate) {
            byte[] out = new byte[mono.length * 2];
            for (int i = 0; i < mono.length; i++) {
                out[i * 2] = (byte) (mono[i] & 0xFF);
                out[i * 2 + 1] = (byte) ((mono[i] >> 8) & 0xFF);
            }
            return out;
        }
        double step = (double) srcRate / (double) dstRate;
        int dstFrames = (int) (srcFrames / step);
        if (dstFrames <= 0) return new byte[0];
        byte[] out = new byte[dstFrames * 2];
        for (int i = 0; i < dstFrames; i++) {
            double pos = i * step;
            int p0 = (int) pos;
            int p1 = Math.min(p0 + 1, srcFrames - 1);
            double frac = pos - p0;
            int v = (int) (mono[p0] * (1 - frac) + mono[p1] * frac);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            out[i * 2] = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    public static void logFirstRead(int sampleRate, int readBytes) {
        if (!loggedFirstRead) {
            loggedFirstRead = true;
            XposedBridge.log(TAG + " AudioRecord.read hooked, sampleRate=" + sampleRate
                    + " firstReadBytes=" + readBytes + " injecting from virtual.mp4");
        }
    }
}
