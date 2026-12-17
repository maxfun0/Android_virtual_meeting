package com.example.vcam;

import android.annotation.SuppressLint;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.SystemClock;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;

// Modified from https://github.com/zhantong/Android-VideoToImages
// Upgraded with flush-based seamless looping and MediaSyncClock A/V lip-sync.
public class VideoToFrames implements Runnable {
    private static final String TAG = "VideoToFrames";
    private static final long DEFAULT_TIMEOUT_US = 10000;

    private static final int COLOR_FormatI420 = 1;
    private static final int COLOR_FormatNV21 = 2;

    private final int decodeColorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;

    private LinkedBlockingQueue<byte[]> mQueue;
    private OutputImageFormat outputImageFormat;
    private volatile boolean stopDecode = false;

    private String videoFilePath;
    private Throwable throwable;
    private Thread childThread;
    private Surface play_surf;
    private int rotationDegrees = 0;
    private long startPositionUs = 0L;
    private volatile long lastRenderedPtsUsField = 0L;

    public void setRotationDegrees(int d) {
        rotationDegrees = d;
    }

    public void setStartPositionUs(long posUs) {
        startPositionUs = Math.max(0L, posUs);
    }

    private Callback callback;

    public interface Callback {
        void onFinishDecode();
        void onDecodeFrame(int index);
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    public void setEnqueue(LinkedBlockingQueue<byte[]> queue) {
        mQueue = queue;
    }

    public void setSaveFrames(String dir, OutputImageFormat imageFormat) throws IOException {
        outputImageFormat = imageFormat;
    }

    public void set_surfcae(Surface player_surface) {
        if (player_surface != null) {
            play_surf = player_surface;
        }
    }

    public void stopDecode() {
        stopDecode = true;
        if (childThread != null) {
            childThread.interrupt();
        }
    }

    public void decode(String videoFilePath) throws Throwable {
        this.videoFilePath = videoFilePath;
        if (childThread == null) {
            childThread = new Thread(this, "decode");
            childThread.start();
            if (throwable != null) {
                throw throwable;
            }
        }
    }

    @Override
    public void run() {
        try {
            videoDecode(videoFilePath);
        } catch (Throwable t) {
            throwable = t;
        }
    }

    @SuppressLint("WrongConstant")
    public void videoDecode(String videoFilePath) throws IOException {
        MediaExtractor extractor = null;
        MediaCodec decoder = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(videoFilePath);
            int trackIndex = selectTrack(extractor);
            if (trackIndex < 0) return;

            extractor.selectTrack(trackIndex);
            MediaFormat mediaFormat = extractor.getTrackFormat(trackIndex);
            String mime = mediaFormat.getString(MediaFormat.KEY_MIME);
            long durationUs = mediaFormat.containsKey(MediaFormat.KEY_DURATION)
                    ? mediaFormat.getLong(MediaFormat.KEY_DURATION) : 0L;
            if (durationUs <= 0L) {
                MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                try {
                    mmr.setDataSource(videoFilePath);
                    String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (d != null) durationUs = Long.parseLong(d) * 1000L;
                } catch (Throwable ignored) {
                } finally {
                    try { mmr.release(); } catch (Throwable ignored) {}
                }
            }
            if (durationUs > 0L) {
                MediaSyncClock.setDurationUs(durationUs);
            }

            if (rotationDegrees != 0) {
                mediaFormat.setInteger(MediaFormat.KEY_ROTATION, rotationDegrees);
            }
            decoder = MediaCodec.createDecoderByType(mime);
            if (isColorFormatSupported(decodeColorFormat, decoder.getCodecInfo().getCapabilitiesForType(mime))) {
                mediaFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, decodeColorFormat);
            }
            // Configure & start ONCE; use flush() on loop for zero-freeze seamless looping
            decoder.configure(mediaFormat, play_surf, null, 0);
            decoder.start();

            decodeLoop(decoder, extractor, durationUs);
        } catch (Throwable ignored) {
        } finally {
            if (lastRenderedPtsUsField > 0L) {
                MediaSyncClock.saveProgressNow(lastRenderedPtsUsField);
            }
            try { if (decoder != null) { decoder.stop(); decoder.release(); } } catch (Throwable ignored) {}
            try { if (extractor != null) { extractor.release(); } } catch (Throwable ignored) {}
            try { HookMain.onVideoDecoderExited(this); } catch (Throwable ignored) {}
        }
    }

    private boolean isColorFormatSupported(int colorFormat, MediaCodecInfo.CodecCapabilities caps) {
        for (int c : caps.colorFormats) {
            if (c == colorFormat) return true;
        }
        return false;
    }

    private void decodeLoop(MediaCodec decoder, MediaExtractor extractor, long durationUs) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean sawInputEOS = false;
        boolean sawOutputEOS = false;

        boolean hasBaseTime = false;
        long baseTimeNs = 0;
        long basePtsUs = 0;
        long lastRenderedPtsUs = 0;
        boolean wasAudioMaster = false;
        int myAudioEpoch = MediaSyncClock.getAudioEpoch();
        long catchUpTargetUs = -1L;
        int outputFrameCount = 0;

        // Honor requested start position (0 = 从头播放, >0 = 继续上次进度播放)
        long initTargetUs = startPositionUs;
        if (VcamConfig.isResumeProgress() && MediaSyncClock.isAudioActive()) {
            long audioPts = MediaSyncClock.getAudioMasterPtsUs();
            if (audioPts > 200_000L) {
                initTargetUs = audioPts;
                wasAudioMaster = true;
                myAudioEpoch = MediaSyncClock.getAudioEpoch();
            }
        }
        if (initTargetUs > 100_000L && (durationUs <= 0L || initTargetUs < durationUs - 300_000L)) {
            extractor.seekTo(initTargetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            catchUpTargetUs = initTargetUs;
            lastRenderedPtsUs = initTargetUs;
            lastRenderedPtsUsField = initTargetUs;
        }

        while (!stopDecode) {
            // Check if audio master wrapped to a new loop epoch while video still had trailing frames
            boolean audioMasterNow = MediaSyncClock.isAudioActive();
            if (audioMasterNow) {
                int curEpoch = MediaSyncClock.getAudioEpoch();
                if (wasAudioMaster && curEpoch != myAudioEpoch) {
                    long targetUs = Math.max(0L, MediaSyncClock.getAudioMasterPtsUs());
                    extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    decoder.flush();
                    sawInputEOS = false;
                    sawOutputEOS = false;
                    hasBaseTime = false;
                    myAudioEpoch = curEpoch;
                    catchUpTargetUs = targetUs > 150_000L ? targetUs : -1L;
                }
            }

            if (!sawInputEOS) {
                int inputBufferId = decoder.dequeueInputBuffer(DEFAULT_TIMEOUT_US);
                if (inputBufferId >= 0) {
                    ByteBuffer inputBuffer = decoder.getInputBuffer(inputBufferId);
                    int sampleSize = extractor.readSampleData(inputBuffer, 0);
                    if (sampleSize < 0) {
                        decoder.queueInputBuffer(inputBufferId, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        sawInputEOS = true;
                    } else {
                        long ptsUs = extractor.getSampleTime();
                        decoder.queueInputBuffer(inputBufferId, 0, sampleSize, ptsUs, 0);
                        extractor.advance();
                    }
                }
            }

            int outputBufferId = decoder.dequeueOutputBuffer(info, DEFAULT_TIMEOUT_US);
            if (outputBufferId >= 0) {
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    sawOutputEOS = true;
                }
                boolean doRender = (info.size != 0);
                if (doRender) {
                    long framePtsUs = Math.max(0L, info.presentationTimeUs);

                    // Fast-forward silently until reaching catch-up target
                    if (catchUpTargetUs > 0 && framePtsUs + 20_000L < catchUpTargetUs) {
                        decoder.releaseOutputBuffer(outputBufferId, false);
                        continue;
                    }
                    catchUpTargetUs = -1L;

                    outputFrameCount++;
                    if (callback != null) {
                        callback.onDecodeFrame(outputFrameCount);
                    }

                    if (play_surf == null) {
                        Image image = decoder.getOutputImage(outputBufferId);
                        if (image != null) {
                            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                            byte[] arr = new byte[buffer.remaining()];
                            buffer.get(arr);
                            if (mQueue != null) {
                                try { mQueue.put(arr); } catch (InterruptedException ignored) {}
                            }
                            if (outputImageFormat != null) {
                                HookMain.data_buffer = getDataFromImage(image, COLOR_FormatNV21);
                            }
                            image.close();
                        }
                    }

                    boolean dropLateFrame = false;
                    audioMasterNow = MediaSyncClock.isAudioActive();
                    if (audioMasterNow) {
                        if (!wasAudioMaster) {
                            wasAudioMaster = true;
                            myAudioEpoch = MediaSyncClock.getAudioEpoch();
                        }
                        // Pace video tightly to audio master clock
                        while (!stopDecode) {
                            long masterUs = MediaSyncClock.getAudioMasterPtsUs();
                            if (masterUs < 0 || MediaSyncClock.getAudioEpoch() != myAudioEpoch) {
                                break;
                            }
                            long diffUs = framePtsUs - masterUs;
                            if (diffUs > 4_000L) {
                                // Video ahead of audio: sleep in short responsive slices
                                long sleepMs = Math.min(diffUs / 1000L, 25L);
                                if (sleepMs > 0) {
                                    try { Thread.sleep(sleepMs); } catch (InterruptedException e) { break; }
                                }
                            } else {
                                // Video behind audio by >120ms: drop frame to catch up immediately
                                if (diffUs < -120_000L && play_surf != null) {
                                    dropLateFrame = true;
                                }
                                break;
                            }
                        }
                    } else {
                        // Free-running monotonic video clock (mic injection OFF)
                        long nowNs = SystemClock.elapsedRealtimeNanos();
                        if (wasAudioMaster || !hasBaseTime) {
                            wasAudioMaster = false;
                            hasBaseTime = true;
                            baseTimeNs = nowNs;
                            basePtsUs = framePtsUs;
                        }
                        long targetNs = baseTimeNs + (framePtsUs - basePtsUs) * 1000L;
                        long waitMs = (targetNs - nowNs) / 1_000_000L;
                        if (waitMs > 0 && waitMs < 2000) {
                            try { Thread.sleep(waitMs); } catch (InterruptedException ignored) {}
                        }
                    }

                    if (play_surf != null && !play_surf.isValid()) {
                        stopDecode = true;
                        try { decoder.releaseOutputBuffer(outputBufferId, false); } catch (Throwable ignored) {}
                        break;
                    }
                    try {
                        decoder.releaseOutputBuffer(outputBufferId, !dropLateFrame && play_surf != null);
                    } catch (Throwable t) {
                        stopDecode = true;
                        break;
                    }
                    lastRenderedPtsUs = framePtsUs;
                    lastRenderedPtsUsField = framePtsUs;
                    MediaSyncClock.onVideoFrame(lastRenderedPtsUs, durationUs);
                } else {
                    decoder.releaseOutputBuffer(outputBufferId, false);
                }
            }

            if (sawOutputEOS && !stopDecode) {
                if (callback != null) {
                    callback.onFinishDecode();
                }
                MediaSyncClock.onPlaybackCompleted();
                // Do NOT loop: hold on the final frame until camera stops or module disables.
                while (!stopDecode) {
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                break;
            }
        }
    }

    private static int selectTrack(MediaExtractor extractor) {
        int numTracks = extractor.getTrackCount();
        for (int i = 0; i < numTracks; i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isImageFormatSupported(Image image) {
        int format = image.getFormat();
        switch (format) {
            case ImageFormat.YUV_420_888:
            case ImageFormat.NV21:
            case ImageFormat.YV12:
                return true;
        }
        return false;
    }

    private static byte[] getDataFromImage(Image image, int colorFormat) {
        if (colorFormat != COLOR_FormatI420 && colorFormat != COLOR_FormatNV21) {
            throw new IllegalArgumentException("only support COLOR_FormatI420 and COLOR_FormatNV21");
        }
        if (!isImageFormatSupported(image)) {
            throw new RuntimeException("can't convert Image to byte array, format " + image.getFormat());
        }
        Rect crop = image.getCropRect();
        int format = image.getFormat();
        int width = crop.width();
        int height = crop.height();
        Image.Plane[] planes = image.getPlanes();
        byte[] data = new byte[width * height * ImageFormat.getBitsPerPixel(format) / 8];
        byte[] rowData = new byte[planes[0].getRowStride()];
        int channelOffset = 0;
        int outputStride = 1;
        for (int i = 0; i < planes.length; i++) {
            switch (i) {
                case 0:
                    channelOffset = 0;
                    outputStride = 1;
                    break;
                case 1:
                    if (colorFormat == COLOR_FormatI420) {
                        channelOffset = width * height;
                        outputStride = 1;
                    } else if (colorFormat == COLOR_FormatNV21) {
                        channelOffset = width * height + 1;
                        outputStride = 2;
                    }
                    break;
                case 2:
                    if (colorFormat == COLOR_FormatI420) {
                        channelOffset = (int) (width * height * 1.25);
                        outputStride = 1;
                    } else if (colorFormat == COLOR_FormatNV21) {
                        channelOffset = width * height;
                        outputStride = 2;
                    }
                    break;
            }
            ByteBuffer buffer = planes[i].getBuffer();
            int rowStride = planes[i].getRowStride();
            int pixelStride = planes[i].getPixelStride();
            int shift = (i == 0) ? 0 : 1;
            int w = width >> shift;
            int h = height >> shift;
            buffer.position(rowStride * (crop.top >> shift) + pixelStride * (crop.left >> shift));
            for (int row = 0; row < h; row++) {
                int length;
                if (pixelStride == 1 && outputStride == 1) {
                    length = w;
                    buffer.get(data, channelOffset, length);
                    channelOffset += length;
                } else {
                    length = (w - 1) * pixelStride + 1;
                    buffer.get(rowData, 0, length);
                    for (int col = 0; col < w; col++) {
                        data[channelOffset] = rowData[col * pixelStride];
                        channelOffset += outputStride;
                    }
                }
                if (row < h - 1) {
                    buffer.position(buffer.position() + rowStride - length);
                }
            }
        }
        return data;
    }
}

enum OutputImageFormat {
    I420("I420"),
    NV21("NV21"),
    JPEG("JPEG");
    private final String friendlyName;

    OutputImageFormat(String friendlyName) {
        this.friendlyName = friendlyName;
    }

    public String toString() {
        return friendlyName;
    }
}
