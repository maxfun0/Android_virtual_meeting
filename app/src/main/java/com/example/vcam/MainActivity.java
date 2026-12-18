package com.example.vcam;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView version_badge;
    private TextView status_pill;
    private TextView video_status;
    private TextView preview_empty_hint;
    private TextView preview_meta_badge;
    private ImageView video_thumb;

    private Switch resume_progress_switch;
    private Switch sensor_land_switch;
    private Switch preview_rotate_switch;
    private Switch disable_switch;
    private Switch play_sound_switch;
    private Switch mic_audio_switch;
    private boolean syncingSwitches = false;

    // In-app video preview player UI & state
    private FrameLayout preview_container;
    private TextureView preview_texture_view;
    private TextView preview_play_overlay;
    private View preview_controls;
    private Button preview_play_btn;
    private SeekBar preview_seekbar;
    private TextView preview_time;
    private Button preview_mute_btn;

    private Surface previewSurface;
    private MediaPlayer previewPlayer;
    private boolean previewPrepared = false;
    private boolean previewMuted = false;
    private boolean pendingStartPreview = false;
    private int pendingSeekMs = 0;
    private boolean userSeeking = false;
    private int previewVideoW = 0;
    private int previewVideoH = 0;
    private String previewLoadedPath = null;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable previewProgressTicker = new Runnable() {
        @Override
        public void run() {
            if (previewPlayer != null && previewPrepared && !userSeeking) {
                try {
                    int pos = previewPlayer.getCurrentPosition();
                    int dur = previewPlayer.getDuration();
                    if (dur > 0) {
                        preview_seekbar.setMax(dur);
                        preview_seekbar.setProgress(Math.min(pos, dur));
                        preview_time.setText(formatMs(pos) + "/" + formatMs(dur));
                    }
                    if (previewPlayer.isPlaying()) {
                        uiHandler.postDelayed(this, 200);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    };

    private static final int REQ_IMPORT_VIDEO = 1001;

    private SharedPreferences prefs() {
        return getSharedPreferences(OutProvider.PREFS_NAME, MODE_PRIVATE);
    }

    private void setPrefFlag(String key, boolean value) {
        prefs().edit().putBoolean(key, value).commit();
        notifyConfigChanged();
        updateHeaderStatusPill();
    }

    private void resetSavedPlaybackProgress() {
        prefs().edit().putLong(OutProvider.KEY_SAVED_POS_US, 0L).commit();
    }

    private void notifyConfigChanged() {
        try {
            Intent i1 = new Intent(VcamConfig.ACTION_CONFIG_CHANGED);
            i1.setPackage("com.tencent.wemeet.app");
            sendBroadcast(i1);
        } catch (Exception ignored) {
        }
        try {
            sendBroadcast(new Intent(VcamConfig.ACTION_CONFIG_CHANGED));
        } catch (Exception ignored) {
        }
    }

    /**
     * One-time migration from legacy .jpg flag files to SharedPreferences,
     * followed by cleanup of any leftover .jpg marker files.
     */
    private void migrateAndCleanLegacyFlags() {
        SharedPreferences sp = prefs();
        File dcimDir = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1");
        File outDir = new File(getFilesDir(), "out");

        if (!sp.getBoolean("migrated_prefs_v5", false)) {
            SharedPreferences.Editor ed = sp.edit();
            if (new File(dcimDir, "sensor_land.jpg").exists()) ed.putBoolean(OutProvider.KEY_SENSOR_LAND, true);
            if (new File(dcimDir, "disable.jpg").exists() || new File(outDir, "disable.jpg").exists()) {
                ed.putBoolean(OutProvider.KEY_DISABLED, true);
            }
            if (new File(dcimDir, "no-silent.jpg").exists()) ed.putBoolean(OutProvider.KEY_PLAY_SOUND, true);
            if (new File(dcimDir, "mic-audio.jpg").exists() || new File(outDir, "mic-audio.jpg").exists()) {
                ed.putBoolean(OutProvider.KEY_MIC_ENABLED, true);
            }
            ed.putBoolean("migrated_prefs_v5", true).commit();
        }
        if (sp.contains("no_toast")) {
            sp.edit().remove("no_toast").commit();
        }

        String[] legacyFlags = {
                "sensor_land.jpg", "disable.jpg", "no-silent.jpg", "no_toast.jpg",
                "mic-audio.jpg", "private_dir.jpg", "force_show.jpg",
                "adapt.jpg", "crop.jpg", "landscape.jpg"
        };
        for (String name : legacyFlags) {
            try {
                File f1 = new File(dcimDir, name);
                if (f1.exists()) f1.delete();
            } catch (Exception ignored) {}
            try {
                File f2 = new File(outDir, name);
                if (f2.exists()) f2.delete();
            } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncSwitchesWithPrefs();
        updateVideoStatus();
        updateHeaderStatusPill();
    }

    @Override
    protected void onPause() {
        super.onPause();
        pausePreviewPlayback();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releasePreviewPlayer();
        if (previewSurface != null) {
            try { previewSurface.release(); } catch (Throwable ignored) {}
            previewSurface = null;
        }
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        migrateAndCleanLegacyFlags();

        version_badge = findViewById(R.id.version_badge);
        status_pill = findViewById(R.id.status_pill);
        video_status = findViewById(R.id.video_status);
        preview_empty_hint = findViewById(R.id.preview_empty_hint);
        preview_meta_badge = findViewById(R.id.preview_meta_badge);
        video_thumb = findViewById(R.id.video_thumb);

        resume_progress_switch = findViewById(R.id.resume_progress_switch);
        sensor_land_switch = findViewById(R.id.sensor_land_switch);
        preview_rotate_switch = findViewById(R.id.preview_rotate_switch);
        disable_switch = findViewById(R.id.switch2);
        play_sound_switch = findViewById(R.id.switch3);
        mic_audio_switch = findViewById(R.id.switch6);

        preview_container = findViewById(R.id.preview_container);
        preview_texture_view = findViewById(R.id.video_preview_texture);
        preview_play_overlay = findViewById(R.id.preview_play_overlay);
        preview_controls = findViewById(R.id.preview_controls);
        preview_play_btn = findViewById(R.id.preview_play_btn);
        preview_seekbar = findViewById(R.id.preview_seekbar);
        preview_time = findViewById(R.id.preview_time);
        preview_mute_btn = findViewById(R.id.preview_mute_btn);

        if (version_badge != null) {
            version_badge.setText("v" + BuildConfig.VERSION_NAME);
        }

        setupPreviewPlayerUi();
        bindRowToggle(R.id.row_resume_progress, resume_progress_switch);
        bindRowToggle(R.id.row_sensor_land, sensor_land_switch);
        bindRowToggle(R.id.row_preview_rotate, preview_rotate_switch);
        bindRowToggle(R.id.row_mic_audio, mic_audio_switch);
        bindRowToggle(R.id.row_play_sound, play_sound_switch);
        bindRowToggle(R.id.row_disable, disable_switch);

        resume_progress_switch.setOnCheckedChangeListener((btn, b) -> {
            if (syncingSwitches) return;
            setPrefFlag(OutProvider.KEY_RESUME_PROGRESS, b);
        });

        sensor_land_switch.setOnCheckedChangeListener((btn, b) -> {
            if (syncingSwitches) return;
            setPrefFlag(OutProvider.KEY_SENSOR_LAND, b);
        });

        preview_rotate_switch.setOnCheckedChangeListener((btn, b) -> {
            if (syncingSwitches) return;
            setPrefFlag(OutProvider.KEY_PREVIEW_ROTATE, b);
        });

        disable_switch.setOnCheckedChangeListener((btn, b) -> {
            if (syncingSwitches) return;
            setPrefFlag(OutProvider.KEY_DISABLED, b);
        });

        play_sound_switch.setOnCheckedChangeListener((btn, b) -> {
            if (syncingSwitches) return;
            setPrefFlag(OutProvider.KEY_PLAY_SOUND, b);
        });

        mic_audio_switch.setOnCheckedChangeListener((btn, b) -> {
            if (syncingSwitches) return;
            setPrefFlag(OutProvider.KEY_MIC_ENABLED, b);
        });

        Button import_button = findViewById(R.id.import_button);
        import_button.setOnClickListener(v -> {
            pausePreviewPlayback();
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("video/*");
            startActivityForResult(intent, REQ_IMPORT_VIDEO);
        });

        Button clear_button = findViewById(R.id.clear_button);
        clear_button.setOnClickListener(v -> {
            releasePreviewPlayer();
            File dir = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/");
            int n = 0;
            for (String name : new String[]{"virtual.mp4", "virtual_adapted.mp4", "virtual_original.mp4"}) {
                File f = new File(dir, name);
                if (f.exists() && f.delete()) n++;
            }
            File internal = new File(getFilesDir(), "out/virtual.mp4");
            if (internal.exists() && internal.delete()) n++;
            resetSavedPlaybackProgress();
            notifyConfigChanged();
            Toast.makeText(this, n > 0 ? "已清除素材" : "当前无可清除素材", Toast.LENGTH_SHORT).show();
            updateVideoStatus();
            updateHeaderStatusPill();
        });

        syncSwitchesWithPrefs();
        updateVideoStatus();
        updateHeaderStatusPill();
    }

    private void bindRowToggle(int rowId, Switch sw) {
        View row = findViewById(rowId);
        if (row != null && sw != null) {
            row.setOnClickListener(v -> sw.toggle());
        }
    }

    private void updateHeaderStatusPill() {
        if (status_pill == null) return;
        boolean disabled = prefs().getBoolean(OutProvider.KEY_DISABLED, false);
        boolean hasVid = resolveCurrentVideoFile() != null;
        if (disabled) {
            status_pill.setText("已临时关闭");
            status_pill.setTextColor(Color.parseColor("#B45309"));
            status_pill.setBackgroundResource(R.drawable.pill_status_off);
        } else if (hasVid) {
            status_pill.setText("已就绪");
            status_pill.setTextColor(Color.parseColor("#15803D"));
            status_pill.setBackgroundResource(R.drawable.pill_status_on);
        } else {
            status_pill.setText("待导入素材");
            status_pill.setTextColor(Color.parseColor("#475569"));
            status_pill.setBackgroundResource(R.drawable.pill_status_idle);
        }
    }

    // ---- In-App Video Preview Player ----

    private void setupPreviewPlayerUi() {
        preview_texture_view.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (previewSurface != null) {
                    try { previewSurface.release(); } catch (Throwable ignored) {}
                }
                previewSurface = new Surface(surface);
                if (previewPlayer != null) {
                    try { previewPlayer.setSurface(previewSurface); } catch (Throwable ignored) {}
                }
                updatePreviewTransform();
                if (pendingStartPreview) {
                    pendingStartPreview = false;
                    startOrResumePreview();
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                updatePreviewTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                pausePreviewPlayback();
                if (previewPlayer != null) {
                    try { previewPlayer.setSurface(null); } catch (Throwable ignored) {}
                }
                if (previewSurface != null) {
                    try { previewSurface.release(); } catch (Throwable ignored) {}
                    previewSurface = null;
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });

        View.OnClickListener toggleListener = v -> {
            if (resolveCurrentVideoFile() == null) return;
            if (previewPlayer != null && previewPrepared) {
                try {
                    if (previewPlayer.isPlaying()) {
                        pausePreviewPlayback();
                    } else {
                        startOrResumePreview();
                    }
                    return;
                } catch (Throwable ignored) {
                }
            }
            startOrResumePreview();
        };
        preview_container.setOnClickListener(toggleListener);
        preview_play_btn.setOnClickListener(toggleListener);

        preview_mute_btn.setOnClickListener(v -> {
            previewMuted = !previewMuted;
            preview_mute_btn.setText(previewMuted ? "静音" : "有声");
            if (previewPlayer != null) {
                try {
                    float vol = previewMuted ? 0f : 1f;
                    previewPlayer.setVolume(vol, vol);
                } catch (Throwable ignored) {
                }
            }
        });

        preview_seekbar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    preview_time.setText(formatMs(progress) + "/" + formatMs(seekBar.getMax()));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                userSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                userSeeking = false;
                int targetMs = seekBar.getProgress();
                if (previewPlayer != null && previewPrepared) {
                    try {
                        previewPlayer.seekTo(targetMs);
                        if (!previewPlayer.isPlaying()) {
                            startOrResumePreview();
                        }
                    } catch (Throwable ignored) {
                    }
                } else if (resolveCurrentVideoFile() != null) {
                    pendingSeekMs = targetMs;
                    startOrResumePreview();
                }
            }
        });
    }

    private void startOrResumePreview() {
        File f = resolveCurrentVideoFile();
        if (f == null || !f.exists()) return;

        if (previewSurface == null || !previewSurface.isValid()) {
            pendingStartPreview = true;
            return;
        }

        String path = f.getAbsolutePath();
        if (previewPlayer != null && previewPrepared && path.equals(previewLoadedPath)) {
            try {
                float vol = previewMuted ? 0f : 1f;
                previewPlayer.setVolume(vol, vol);
                previewPlayer.setSurface(previewSurface);
                int dur = previewPlayer.getDuration();
                int cur = previewPlayer.getCurrentPosition();
                if (pendingSeekMs > 0) {
                    previewPlayer.seekTo(pendingSeekMs);
                    pendingSeekMs = 0;
                } else if (dur > 0 && cur >= dur - 200) {
                    previewPlayer.seekTo(0);
                }
                previewPlayer.start();
                setPreviewKeepScreenOn(true);
                updatePreviewTransform();
                video_thumb.setVisibility(View.GONE);
                preview_play_overlay.setVisibility(View.GONE);
                preview_play_btn.setText("暂停");
                uiHandler.removeCallbacks(previewProgressTicker);
                uiHandler.post(previewProgressTicker);
                return;
            } catch (Throwable ignored) {
                releasePreviewPlayer();
            }
        }

        releasePreviewPlayer();
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            mp.setSurface(previewSurface);
            mp.setLooping(false);
            float vol = previewMuted ? 0f : 1f;
            mp.setVolume(vol, vol);
            mp.setDataSource(path);

            mp.setOnVideoSizeChangedListener((m, width, height) -> {
                if (width > 0 && height > 0) {
                    previewVideoW = width;
                    previewVideoH = height;
                    updatePreviewTransform();
                }
            });

            mp.setOnPreparedListener(readyMp -> {
                if (previewPlayer != readyMp) return;
                previewPrepared = true;
                int dur = readyMp.getDuration();
                if (dur > 0) {
                    preview_seekbar.setMax(dur);
                    preview_time.setText(formatMs(pendingSeekMs) + "/" + formatMs(dur));
                }
                if (pendingSeekMs > 0 && (dur <= 0 || pendingSeekMs < dur)) {
                    readyMp.seekTo(pendingSeekMs);
                }
                pendingSeekMs = 0;
                updatePreviewTransform();
                readyMp.start();
                setPreviewKeepScreenOn(true);
                video_thumb.setVisibility(View.GONE);
                preview_play_overlay.setVisibility(View.GONE);
                preview_play_btn.setText("暂停");
                uiHandler.removeCallbacks(previewProgressTicker);
                uiHandler.post(previewProgressTicker);
            });

            mp.setOnCompletionListener(doneMp -> {
                if (previewPlayer != doneMp) return;
                setPreviewKeepScreenOn(false);
                uiHandler.removeCallbacks(previewProgressTicker);
                try {
                    int dur = doneMp.getDuration();
                    if (dur > 0) {
                        preview_seekbar.setMax(dur);
                        preview_seekbar.setProgress(dur);
                        preview_time.setText(formatMs(dur) + "/" + formatMs(dur));
                    }
                } catch (Throwable ignored) {}
                pendingSeekMs = 0;
                if (preview_play_btn != null) preview_play_btn.setText("重播");
                if (preview_play_overlay != null) preview_play_overlay.setVisibility(View.VISIBLE);
            });

            mp.setOnErrorListener((errMp, what, extra) -> {
                if (previewPlayer == errMp) {
                    releasePreviewPlayer();
                    Toast.makeText(MainActivity.this, "预览播放失败（编码不支持）", Toast.LENGTH_SHORT).show();
                }
                return true;
            });

            previewPlayer = mp;
            previewLoadedPath = path;
            previewPrepared = false;
            mp.prepareAsync();
        } catch (Throwable t) {
            try { mp.release(); } catch (Throwable ignored) {}
            releasePreviewPlayer();
            Toast.makeText(this, "无法预览视频：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void setPreviewKeepScreenOn(boolean keep) {
        try {
            if (keep) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        } catch (Throwable ignored) {}
        if (preview_texture_view != null) {
            preview_texture_view.setKeepScreenOn(keep);
        }
    }

    private void pausePreviewPlayback() {
        setPreviewKeepScreenOn(false);
        uiHandler.removeCallbacks(previewProgressTicker);
        pendingStartPreview = false;
        if (previewPlayer != null && previewPrepared) {
            try {
                if (previewPlayer.isPlaying()) {
                    previewPlayer.pause();
                }
            } catch (Throwable ignored) {
            }
        }
        if (preview_play_btn != null) preview_play_btn.setText("播放");
        if (preview_play_overlay != null && resolveCurrentVideoFile() != null) {
            preview_play_overlay.setVisibility(View.VISIBLE);
        }
    }

    private void releasePreviewPlayer() {
        setPreviewKeepScreenOn(false);
        uiHandler.removeCallbacks(previewProgressTicker);
        pendingStartPreview = false;
        pendingSeekMs = 0;
        previewPrepared = false;
        previewLoadedPath = null;
        if (previewPlayer != null) {
            try { previewPlayer.stop(); } catch (Throwable ignored) {}
            try { previewPlayer.release(); } catch (Throwable ignored) {}
            previewPlayer = null;
        }
        if (video_thumb != null) video_thumb.setVisibility(View.VISIBLE);
        if (preview_play_btn != null) preview_play_btn.setText("播放");
        if (preview_seekbar != null) preview_seekbar.setProgress(0);
    }

    private void updatePreviewTransform() {
        if (preview_texture_view == null || previewVideoW <= 0 || previewVideoH <= 0) return;
        int viewW = preview_texture_view.getWidth();
        int viewH = preview_texture_view.getHeight();
        if (viewW <= 0 || viewH <= 0) return;

        float viewRatio = (float) viewW / (float) viewH;
        float videoRatio = (float) previewVideoW / (float) previewVideoH;
        float scaleX = 1f;
        float scaleY = 1f;
        if (videoRatio > viewRatio) {
            scaleY = viewRatio / videoRatio;
        } else {
            scaleX = videoRatio / viewRatio;
        }
        Matrix m = new Matrix();
        m.setScale(scaleX, scaleY, viewW / 2f, viewH / 2f);
        preview_texture_view.setTransform(m);
    }

    private static String formatMs(int ms) {
        if (ms < 0) ms = 0;
        int totalSec = ms / 1000;
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format(Locale.US, "%02d:%02d", min, sec);
    }

    private File resolveCurrentVideoFile() {
        File f = new File(getFilesDir(), "out/virtual.mp4");
        if (f.exists() && f.length() > 0) return f;
        f = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/virtual.mp4");
        if (f.exists() && f.length() > 0) return f;
        f = new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/Android/data/com.tencent.wemeet.app/files/Camera1/virtual.mp4");
        if (f.exists() && f.length() > 0) return f;
        return null;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT_VIDEO || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        releasePreviewPlayer();
        Uri uri = data.getData();
        video_status.setText("正在导入…");
        new Thread(() -> {
            boolean ok = false;
            String errMsg = null;
            try {
                File outDir = new File(getFilesDir(), "out");
                if (!outDir.exists()) outDir.mkdirs();
                File tmp = new File(outDir, "virtual.mp4.tmp");
                File dest = new File(outDir, "virtual.mp4");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new IOException("无法读取所选文件");
                    byte[] buf = new byte[1024 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                }
                if (dest.exists()) dest.delete();
                if (!tmp.renameTo(dest)) throw new IOException("写入内部存储失败");
                resetSavedPlaybackProgress();
                if (hasStoragePermission()) {
                    try {
                        File dcimDir = new File(Environment.getExternalStorageDirectory()
                                .getAbsolutePath() + "/DCIM/Camera1/");
                        if (!dcimDir.exists()) dcimDir.mkdirs();
                        File dcimFile = new File(dcimDir, "virtual.mp4");
                        if (dcimFile.exists()) dcimFile.delete();
                        try {
                            java.nio.file.Files.createLink(dcimFile.toPath(), dest.toPath());
                        } catch (Exception linkFail) {
                            try (InputStream in = new FileInputStream(dest);
                                 OutputStream out = new FileOutputStream(dcimFile)) {
                                byte[] buf = new byte[1024 * 1024];
                                int n;
                                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
                ok = true;
            } catch (Exception e) {
                errMsg = e.getMessage();
            }
            if (ok) {
                try {
                    Intent push = new Intent("com.example.vcam.PUSH_MATERIAL");
                    push.setPackage("com.tencent.wemeet.app");
                    sendBroadcast(push);
                } catch (Exception ignored) {}
                notifyConfigChanged();
            }
            final boolean importOk = ok;
            final String finalErr = errMsg;
            runOnUiThread(() -> {
                Toast.makeText(this,
                        importOk ? "导入完成，已推送同步" : ("导入失败：" + finalErr),
                        Toast.LENGTH_SHORT).show();
                updateVideoStatus();
                updateHeaderStatusPill();
            });
        }).start();
    }

    private void updateVideoStatus() {
        if (video_status == null) return;
        File f = resolveCurrentVideoFile();
        if (f == null) {
            releasePreviewPlayer();
            if (preview_controls != null) preview_controls.setVisibility(View.GONE);
            if (preview_play_overlay != null) preview_play_overlay.setVisibility(View.GONE);
            if (preview_meta_badge != null) preview_meta_badge.setVisibility(View.GONE);
            if (preview_empty_hint != null) preview_empty_hint.setVisibility(View.VISIBLE);
            if (video_thumb != null) video_thumb.setImageDrawable(null);
            video_status.setText("未导入");
            return;
        }

        if (preview_empty_hint != null) preview_empty_hint.setVisibility(View.GONE);
        if (preview_controls != null) preview_controls.setVisibility(View.VISIBLE);
        boolean isPlayingNow = false;
        try {
            isPlayingNow = (previewPlayer != null && previewPrepared && previewPlayer.isPlaying());
        } catch (Throwable ignored) {}
        if (preview_play_overlay != null) {
            preview_play_overlay.setVisibility(isPlayingNow ? View.GONE : View.VISIBLE);
        }

        final String sizeStr = String.format(Locale.US, "%.1f MB", f.length() / 1048576.0);
        video_status.setText("已就绪 · " + sizeStr);

        final File videoFile = f;
        new Thread(() -> {
            String badge = sizeStr;
            Bitmap thumb = null;
            int durMs = 0;
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(videoFile.getAbsolutePath());
                String w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                durMs = dur == null ? 0 : (int) Long.parseLong(dur);
                if (w != null && h != null) {
                    badge = w + "×" + h + " · " + formatMs(durMs) + " · " + sizeStr;
                } else if (durMs > 0) {
                    badge = formatMs(durMs) + " · " + sizeStr;
                }
                Bitmap bmp = mmr.getFrameAtTime(1000000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (bmp == null) {
                    bmp = mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                }
                if (bmp != null && bmp.getWidth() > 640) {
                    thumb = Bitmap.createScaledBitmap(bmp, 640,
                            Math.max(1, bmp.getHeight() * 640 / bmp.getWidth()), true);
                } else {
                    thumb = bmp;
                }
            } catch (Exception ignored) {
            } finally {
                try { mmr.release(); } catch (Exception ignored) {}
            }
            final String badgeFinal = badge;
            final Bitmap thumbFinal = thumb;
            final int durFinal = durMs;
            runOnUiThread(() -> {
                if (video_thumb != null && thumbFinal != null) {
                    video_thumb.setImageBitmap(thumbFinal);
                }
                if (preview_meta_badge != null) {
                    preview_meta_badge.setText(badgeFinal);
                    preview_meta_badge.setVisibility(View.VISIBLE);
                }
                if (durFinal > 0 && preview_seekbar != null && (previewPlayer == null || !previewPrepared)) {
                    preview_seekbar.setMax(durFinal);
                    preview_time.setText("00:00/" + formatMs(durFinal));
                }
            });
        }).start();
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return this.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_DENIED
                    && this.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_DENIED;
        }
        return true;
    }

    private void syncSwitchesWithPrefs() {
        SharedPreferences sp = prefs();
        syncingSwitches = true;
        try {
            if (resume_progress_switch != null) resume_progress_switch.setChecked(sp.getBoolean(OutProvider.KEY_RESUME_PROGRESS, false));
            if (sensor_land_switch != null) sensor_land_switch.setChecked(sp.getBoolean(OutProvider.KEY_SENSOR_LAND, false));
            if (preview_rotate_switch != null) preview_rotate_switch.setChecked(sp.getBoolean(OutProvider.KEY_PREVIEW_ROTATE, false));
            if (disable_switch != null) disable_switch.setChecked(sp.getBoolean(OutProvider.KEY_DISABLED, false));
            if (play_sound_switch != null) play_sound_switch.setChecked(sp.getBoolean(OutProvider.KEY_PLAY_SOUND, false));
            if (mic_audio_switch != null) mic_audio_switch.setChecked(sp.getBoolean(OutProvider.KEY_MIC_ENABLED, false));
        } finally {
            syncingSwitches = false;
        }
    }
}
