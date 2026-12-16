package com.example.vcam;


import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {

    private Switch sensor_land_switch;
    private Switch disable_switch;
    private Switch play_sound_switch;
    private Switch disable_toast_switch;
    private Switch mic_audio_switch;
    private TextView video_status;
    private ImageView video_thumb;
    private static final int REQ_IMPORT_VIDEO = 1001;
    private static final int REQ_GRANT_TENCENT_DIR = 1002;

    private SharedPreferences prefs() {
        return getSharedPreferences(OutProvider.PREFS_NAME, MODE_PRIVATE);
    }

    private void setPrefFlag(String key, boolean value) {
        prefs().edit().putBoolean(key, value).commit();
        notifyConfigChanged();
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
     * followed by cleanup of all leftover .jpg flag files.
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
            if (new File(dcimDir, "no_toast.jpg").exists()) ed.putBoolean(OutProvider.KEY_NO_TOAST, true);
            if (new File(dcimDir, "mic-audio.jpg").exists() || new File(outDir, "mic-audio.jpg").exists()) {
                ed.putBoolean(OutProvider.KEY_MIC_ENABLED, true);
            }
            ed.putBoolean("migrated_prefs_v5", true).commit();
        }

        // Remove any legacy .jpg flag files so DCIM/Gallery stays completely clean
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
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (grantResults.length > 0) {
            if (grantResults[0] == PackageManager.PERMISSION_DENIED) {
                Toast.makeText(MainActivity.this, R.string.permission_lack_warn, Toast.LENGTH_SHORT).show();
            } else {
                File camera_dir = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/");
                if (!camera_dir.exists()) {
                    camera_dir.mkdirs();
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        sync_statue_with_prefs();
        update_video_status();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        migrateAndCleanLegacyFlags();

        sensor_land_switch = findViewById(R.id.sensor_land_switch);
        disable_switch = findViewById(R.id.switch2);
        play_sound_switch = findViewById(R.id.switch3);
        disable_toast_switch = findViewById(R.id.switch5);
        mic_audio_switch = findViewById(R.id.switch6);
        video_status = findViewById(R.id.video_status);
        video_thumb = findViewById(R.id.video_thumb);

        sensor_land_switch.setOnCheckedChangeListener((btn, b) -> {
            if (!btn.isPressed()) return;
            setPrefFlag(OutProvider.KEY_SENSOR_LAND, b);
            Toast.makeText(this, b ? "已开启传感器伪装横屏" : "已关闭传感器伪装横屏",
                    Toast.LENGTH_SHORT).show();
        });

        Button clear_button = findViewById(R.id.clear_button);
        clear_button.setOnClickListener(v -> {
            File dir = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/");
            int n = 0;
            for (String name : new String[]{"virtual.mp4", "virtual_adapted.mp4", "virtual_original.mp4"}) {
                File f = new File(dir, name);
                if (f.exists() && f.delete()) n++;
            }
            File internal = new File(getFilesDir(), "out/virtual.mp4");
            if (internal.exists() && internal.delete()) n++;
            getSharedPreferences("vcam", MODE_PRIVATE).edit()
                    .putString("last_import_result", "已清除素材 " + n + " 个文件").apply();
            notifyConfigChanged();
            Toast.makeText(this, "已清除素材 " + n + " 个文件", Toast.LENGTH_SHORT).show();
            update_video_status();
        });

        Button import_button = findViewById(R.id.import_button);
        import_button.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("video/*");
            startActivityForResult(intent, REQ_IMPORT_VIDEO);
        });

        disable_switch.setOnCheckedChangeListener((compoundButton, b) -> {
            if (compoundButton.isPressed()) {
                setPrefFlag(OutProvider.KEY_DISABLED, b);
                sync_statue_with_prefs();
            }
        });

        play_sound_switch.setOnCheckedChangeListener((compoundButton, b) -> {
            if (compoundButton.isPressed()) {
                SharedPreferences.Editor ed = prefs().edit().putBoolean(OutProvider.KEY_PLAY_SOUND, b);
                if (b) {
                    ed.putBoolean(OutProvider.KEY_MIC_ENABLED, false);
                }
                ed.commit();
                notifyConfigChanged();
                sync_statue_with_prefs();
            }
        });

        disable_toast_switch.setOnCheckedChangeListener((compoundButton, b) -> {
            if (compoundButton.isPressed()) {
                setPrefFlag(OutProvider.KEY_NO_TOAST, b);
                sync_statue_with_prefs();
            }
        });

        mic_audio_switch.setOnCheckedChangeListener((compoundButton, b) -> {
            if (compoundButton.isPressed()) {
                SharedPreferences.Editor ed = prefs().edit().putBoolean(OutProvider.KEY_MIC_ENABLED, b);
                if (b) {
                    ed.putBoolean(OutProvider.KEY_PLAY_SOUND, false);
                }
                ed.commit();
                notifyConfigChanged();
                sync_statue_with_prefs();
            }
        });

        sync_statue_with_prefs();
        update_video_status();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_GRANT_TENCENT_DIR) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri treeUri = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(treeUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (Exception ignored) {}
                getSharedPreferences("vcam", MODE_PRIVATE).edit()
                        .putString("tencent_tree_uri", treeUri.toString()).apply();
                Toast.makeText(this, "已授权，正在复制到腾讯目录...", Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    File dcimFile = new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                            + "/DCIM/Camera1/virtual.mp4");
                    String r = dcimFile.exists() ? copyViaSafTree(dcimFile)
                            : "DCIM里还没有virtual.mp4，请先导入视频";
                    runOnUiThread(() -> {
                        Toast.makeText(this, "SAF复制到腾讯目录：" + r, Toast.LENGTH_LONG).show();
                        update_video_status();
                    });
                }).start();
            }
            return;
        }
        if (requestCode != REQ_IMPORT_VIDEO || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        video_status.setText("正在导入视频...");
        new Thread(() -> {
            String msg;
            try {
                File outDir = new File(getFilesDir(), "out");
                if (!outDir.exists()) outDir.mkdirs();
                File tmp = new File(outDir, "virtual.mp4.tmp");
                File dest = new File(outDir, "virtual.mp4");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new IOException("openInputStream returned null");
                    byte[] buf = new byte[1024 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                }
                if (dest.exists()) dest.delete();
                if (!tmp.renameTo(dest)) throw new IOException("rename failed");
                StringBuilder sb = new StringBuilder();
                sb.append("\nOK ").append(dest.getAbsolutePath())
                  .append(" ").append(dest.length()).append("B");
                sb.append("\n画面适配：原样导入，未修改视频");
                if (has_permission()) {
                    try {
                        File dcimDir = new File(Environment.getExternalStorageDirectory()
                                .getAbsolutePath() + "/DCIM/Camera1/");
                        if (!dcimDir.exists()) dcimDir.mkdirs();
                        File dcimFile = new File(dcimDir, "virtual.mp4");
                        if (dcimFile.exists()) dcimFile.delete();
                        try {
                            java.nio.file.Files.createLink(dcimFile.toPath(), dest.toPath());
                            sb.append("\nDCIM兼容副本：硬链接（未重复拷贝）");
                        } catch (Exception linkFail) {
                            try (InputStream in = new FileInputStream(dest);
                                 OutputStream out = new FileOutputStream(dcimFile)) {
                                byte[] buf = new byte[1024 * 1024];
                                int n;
                                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                            }
                            sb.append("\nDCIM兼容副本：已拷贝");
                        }
                    } catch (Exception e) {
                        sb.append("\nDCIM兼容副本失败（不影响内部素材同步）：").append(e.getMessage());
                    }
                }
                sb.append("\n已推送目标进程同步");
                msg = "导入完成" + sb;
            } catch (Exception e) {
                msg = "导入失败：" + e;
            }
            String finalMsg = msg;
            getSharedPreferences("vcam", MODE_PRIVATE).edit()
                    .putString("last_import_result", finalMsg).apply();
            try {
                Intent push = new Intent("com.example.vcam.PUSH_MATERIAL");
                push.setPackage("com.tencent.wemeet.app");
                sendBroadcast(push);
            } catch (Exception ignored) {}
            notifyConfigChanged();
            runOnUiThread(() -> {
                Toast.makeText(this, finalMsg, Toast.LENGTH_LONG).show();
                update_video_status();
            });
        }).start();
    }

    private String copyViaSafTree(File src) {
        try {
            String uriStr = getSharedPreferences("vcam", MODE_PRIVATE).getString("tencent_tree_uri", null);
            if (uriStr == null) return "未授权";
            Uri treeUri = Uri.parse(uriStr);
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri treeDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId);
            Uri targetDirUri = treeDocUri;
            if (!treeDocId.endsWith("Camera1")) {
                Uri child = findChild(treeUri, treeDocId, "Camera1");
                if (child == null) {
                    child = DocumentsContract.createDocument(getContentResolver(), treeDocUri,
                            DocumentsContract.Document.MIME_TYPE_DIR, "Camera1");
                }
                if (child != null) targetDirUri = child;
            }
            String targetDocId = DocumentsContract.getDocumentId(targetDirUri);
            Uri existing = findChild(treeUri, targetDocId, "virtual.mp4");
            if (existing != null) {
                try { DocumentsContract.deleteDocument(getContentResolver(), existing); }
                catch (Exception ignored) {}
            }
            Uri doc = DocumentsContract.createDocument(getContentResolver(), targetDirUri,
                    "video/mp4", "virtual.mp4");
            if (doc == null) return "失败：createDocument返回null";
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = getContentResolver().openOutputStream(doc, "wt")) {
                if (out == null) return "失败：openOutputStream返回null";
                byte[] buf = new byte[1024 * 256];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            }
            return "成功";
        } catch (Exception e) {
            return "失败：" + e;
        }
    }

    private Uri findChild(Uri treeUri, String parentDocId, String name) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        try (android.database.Cursor c = getContentResolver().query(childrenUri,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    if (name.equals(c.getString(1))) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0));
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void update_video_status() {
        if (video_status == null) return;
        File f = new File(getFilesDir(), "out/virtual.mp4");
        if (!f.exists()) {
            f = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/virtual.mp4");
        }
        File f2 = new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/Android/data/com.tencent.wemeet.app/files/Camera1/virtual.mp4");
        if (!f.exists() && f2.exists()) f = f2;
        if (!f.exists()) {
            String last0 = getSharedPreferences("vcam", MODE_PRIVATE).getString("last_import_result", "");
            video_status.setText((last0.isEmpty() ? "" : "上次导入结果：\n" + last0 + "\n\n")
                    + "当前视频：无（点导入视频选择素材）");
            if (video_thumb != null) video_thumb.setImageDrawable(null);
            return;
        }
        final File videoFile = f;
        new Thread(() -> {
            String meta = "";
            Bitmap thumb = null;
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(videoFile.getAbsolutePath());
                String w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                long sec = dur == null ? 0 : Long.parseLong(dur) / 1000;
                meta = w + "x" + h + "，" + sec + "秒，";
                Bitmap bmp = mmr.getFrameAtTime(1000000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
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
            final String metaFinal = meta;
            final Bitmap thumbFinal = thumb;
            runOnUiThread(() -> {
                if (video_thumb != null && thumbFinal != null) {
                    video_thumb.setImageBitmap(thumbFinal);
                }
                if (!metaFinal.isEmpty() && video_status != null) {
                    String cur = video_status.getText().toString();
                    if (!cur.contains(metaFinal)) {
                        video_status.setText(cur.replace("当前视频：", "当前视频：" + metaFinal));
                    }
                }
            });
        }).start();
        String last = getSharedPreferences("vcam", MODE_PRIVATE).getString("last_import_result", "");
        video_status.setText((last.isEmpty() ? "" : "上次导入结果：\n" + last + "\n\n")
                + "当前视频：" + String.format("%.1f MB", f.length() / 1048576.0)
                + "\n" + f.getAbsolutePath());
    }

    private boolean has_permission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return this.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_DENIED
                    && this.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_DENIED;
        }
        return true;
    }

    private void sync_statue_with_prefs() {
        SharedPreferences sp = prefs();
        if (sensor_land_switch != null) sensor_land_switch.setChecked(sp.getBoolean(OutProvider.KEY_SENSOR_LAND, false));
        if (disable_switch != null) disable_switch.setChecked(sp.getBoolean(OutProvider.KEY_DISABLED, false));
        if (play_sound_switch != null) play_sound_switch.setChecked(sp.getBoolean(OutProvider.KEY_PLAY_SOUND, false));
        if (disable_toast_switch != null) disable_toast_switch.setChecked(sp.getBoolean(OutProvider.KEY_NO_TOAST, false));
        if (mic_audio_switch != null) mic_audio_switch.setChecked(sp.getBoolean(OutProvider.KEY_MIC_ENABLED, false));
    }
}
