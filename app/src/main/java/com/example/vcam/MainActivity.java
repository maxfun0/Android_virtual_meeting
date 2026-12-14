package com.example.vcam;


import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.util.Log;
import android.widget.Button;
import android.widget.CompoundButton;
import android.media.MediaMetadataRetriever;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.widget.Switch;
import android.graphics.Bitmap;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {

    private Switch disable_switch;
    private Switch play_sound_switch;
    private Switch disable_toast_switch;
    private Switch mic_audio_switch;
    private TextView video_status;
    private ImageView video_thumb;
    private static final int REQ_IMPORT_VIDEO = 1001;
    private static final int REQ_GRANT_TENCENT_DIR = 1002;
    private static final String TENCENT_DIR = "/Android/data/com.tencent.wemeet.app/files/Camera1/";

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (grantResults.length > 0) {
            if (grantResults[0] == PackageManager.PERMISSION_DENIED) {
                Toast.makeText(MainActivity.this, R.string.permission_lack_warn, Toast.LENGTH_SHORT).show();
            }else {
                File camera_dir = new File (Environment.getExternalStorageDirectory().getAbsolutePath()+"/DCIM/Camera1/");
                if (!camera_dir.exists()){
                    camera_dir.mkdir();
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        sync_statue_with_files();
        update_video_status();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        disable_switch = findViewById(R.id.switch2);
        play_sound_switch = findViewById(R.id.switch3);
        disable_toast_switch = findViewById(R.id.switch5);
        mic_audio_switch = findViewById(R.id.switch6);
        video_status = findViewById(R.id.video_status);
        video_thumb = findViewById(R.id.video_thumb);



        Switch sensor_land_switch = findViewById(R.id.sensor_land_switch);
        sensor_land_switch.setChecked(new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/DCIM/Camera1/sensor_land.jpg").exists());
        sensor_land_switch.setOnCheckedChangeListener((btn, b) -> {
            if (!btn.isPressed()) return;
            if (!has_permission()) {
                request_permission();
                btn.setChecked(new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                        + "/DCIM/Camera1/sensor_land.jpg").exists());
                return;
            }
            File f = new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                    + "/DCIM/Camera1/sensor_land.jpg");
            try {
                if (b) { f.getParentFile().mkdirs(); f.createNewFile(); }
                else f.delete();
            } catch (Exception ignored) {}
            Toast.makeText(this, b ? "已开启传感器伪装横屏，重启腾讯会议生效" : "已关闭传感器伪装横屏，重启腾讯会议生效",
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
            Toast.makeText(this, "已清除素材 " + n + " 个文件", Toast.LENGTH_SHORT).show();
            update_video_status();
        });
        Button import_button = findViewById(R.id.import_button);
        import_button.setOnClickListener(v -> {
            if (!has_permission()) {
                request_permission();
                Toast.makeText(this, "请先授予文件访问权限，再点导入", Toast.LENGTH_LONG).show();
                return;
            }
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("video/*");
            startActivityForResult(intent, REQ_IMPORT_VIDEO);
        });
        update_video_status();



        sync_statue_with_files();



        disable_switch.setOnCheckedChangeListener((compoundButton, b) -> {
            if (compoundButton.isPressed()) {
                if (!has_permission()) {
                    request_permission();
                } else {
                    setFlagFile("disable.jpg", b);
                }
                sync_statue_with_files();
            }
        });


        play_sound_switch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton compoundButton, boolean b) {
                if (compoundButton.isPressed()) {
                    if (!has_permission()) {
                        request_permission();
                    } else {
                        File play_sound_switch = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/no-silent.jpg");
                        if (play_sound_switch.exists() != b){
                            if (b){
                                try {
                                    play_sound_switch.createNewFile();
                                } catch (IOException e) {
                                    e.printStackTrace();
                                }
                            }else {
                                play_sound_switch.delete();
                            }
                        }
                    }
                    if (b) {
                        setFlagFile("mic-audio.jpg", false);
                    }
                    sync_statue_with_files();
                }
            }
        });



        disable_toast_switch.setOnCheckedChangeListener((compoundButton, b) -> {
            if (compoundButton.isPressed()) {
                if (!has_permission()) {
                    request_permission();
                } else {
                    File disable_toast_file = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/no_toast.jpg");
                    if (disable_toast_file.exists() != b){
                        if (b){
                            try {
                                disable_toast_file.createNewFile();
                            } catch (IOException e) {
                                e.printStackTrace();
                            }
                        }else {
                            disable_toast_file.delete();
                        }
                    }
                }
                sync_statue_with_files();
            }
        });

        mic_audio_switch.setOnCheckedChangeListener((compoundButton, b) -> {
            if (compoundButton.isPressed()) {
                if (!has_permission()) {
                    request_permission();
                } else {
                    setFlagFile("mic-audio.jpg", b);
                    if (b) {
                        new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                                + "/DCIM/Camera1/no-silent.jpg").delete();
                    }
                }
                sync_statue_with_files();
            }
        });


    }

    private void setFlagFile(String name, boolean enabled) {
        File[] targets = new File[] {
            new File(new File(getFilesDir(), "out"), name),
            new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/" + name)
        };
        for (File f : targets) {
            try {
                if (enabled) {
                    if (f.getParentFile() != null && !f.getParentFile().exists()) {
                        f.getParentFile().mkdirs();
                    }
                    try (FileOutputStream fos = new FileOutputStream(f)) {
                        fos.write('1');
                    }
                } else {
                    if (f.exists()) f.delete();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private boolean isFlagFileSet(String name) {
        File internal = new File(new File(getFilesDir(), "out"), name);
        File dcim = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/" + name);
        return internal.exists() || dcim.exists();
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
                // One copy only, into the module-internal material dir
                // (files/out). Provider sync + push deliver it into
                // Tencent's internal dir; the old flow copied the file
                // up to four times (DCIM, Tencent external, internal
                // mirror, root/SAF) and visibly lagged the phone.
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
                // DCIM compat copy for switch files / older paths:
                // hard link if possible (no data copy), else copy.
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
                sb.append("\n已推送腾讯进程同步");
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
            runOnUiThread(() -> {
                Toast.makeText(this, finalMsg, Toast.LENGTH_LONG).show();
                update_video_status();
            });
        }).start();
    }




    private String mirrorToInternal(File dcmiFile) {
        try {
            File dir = new File(getFilesDir(), "out");
            if (!dir.exists()) dir.mkdirs();
            File dest = new File(dir, "virtual.mp4");
            // Write to a tmp file and rename, so a sync running at the
            // same moment never copies a half-written material file.
            File tmp = new File(dir, "virtual.mp4.tmp");
            try (InputStream in = new FileInputStream(dcmiFile);
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1024 * 256];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            }
            if (tmp.length() != dcmiFile.length()) {
                tmp.delete();
                return "模块内部素材镜像失败：大小不符 tmp=" + tmp.length()
                        + " src=" + dcmiFile.length();
            }
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) return "模块内部素材镜像失败：rename失败";
            return "模块内部素材：files/out/virtual.mp4 " + dest.length() + "B（全机唯一源）";
        } catch (Exception e) {
            return "模块内部素材镜像失败：" + e.getMessage();
        }
    }







    private String copyViaRoot(File src, File dest) {
        try {
            String script = "mkdir -p '" + dest.getParentFile().getAbsolutePath() + "'"
                    + " && cp -f '" + src.getAbsolutePath() + "' '" + dest.getAbsolutePath() + "'"
                    + " && chmod 664 '" + dest.getAbsolutePath() + "'"
                    + " && sync && stat -c %s '" + dest.getAbsolutePath() + "'";
            Process proc = Runtime.getRuntime().exec(new String[]{"su", "-c", script});
            String out = new String(readAll(proc.getInputStream())).trim();
            String err = new String(readAll(proc.getErrorStream())).trim();
            int code = proc.waitFor();
            if (code == 0 && out.equals(String.valueOf(src.length()))) {
                return "成功 " + out + "B";
            }
            return "失败 code=" + code + " out=" + out + " err=" + err
                    + "（请确认已给本App root权限，或点下方授权按钮）";
        } catch (Exception e) {
            return "失败：" + e + "（无root或未授权，请点下方授权按钮）";
        }
    }

    private byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private String copyViaSafTree(File src) {
        try {
            String uriStr = getSharedPreferences("vcam", MODE_PRIVATE).getString("tencent_tree_uri", null);
            if (uriStr == null) return "未授权，请点“授权腾讯目录”按钮选择该文件夹";
            Uri treeUri = Uri.parse(uriStr);
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri treeDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId);
            // If user granted .../files, descend into Camera1; if they
            // granted .../files/Camera1 directly, write there.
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
            try (InputStream in = new java.io.FileInputStream(src);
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
            return;
        }
        String info = "";
        // Metadata + thumbnail decode off the UI thread; a 1920x1080
        // frame decode on the main thread visibly stutters import.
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
                        video_status.setText(cur.replace("当前视频：",
                                "当前视频：" + metaFinal));
                    }
                }
            });
        }).start();
        String last = getSharedPreferences("vcam", MODE_PRIVATE).getString("last_import_result", "");
        video_status.setText((last.isEmpty() ? "" : "上次导入结果：\n" + last + "\n\n")
                + "当前视频：" + info + String.format("%.1f MB", f.length() / 1048576.0)
                + "\n" + f.getAbsolutePath()
);
    }

    private void request_permission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                } catch (Exception e) {
                    try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
                    catch (Exception ignored) {}
                }
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (this.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_DENIED
                    || this.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_DENIED) {
                AlertDialog.Builder builder = new AlertDialog.Builder(MainActivity.this);
                builder.setTitle(R.string.permission_lack_warn);
                builder.setMessage(R.string.permission_description);

                builder.setNegativeButton(R.string.negative, (dialogInterface, i) -> Toast.makeText(MainActivity.this, R.string.permission_lack_warn, Toast.LENGTH_SHORT).show());

                builder.setPositiveButton(R.string.positive, (dialogInterface, i) -> requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1));
                builder.show();
            }
        }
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


    private void sync_statue_with_files() {
        Log.d(this.getApplication().getPackageName(), "【VCAM】[sync]同步开关状态");

        if (!has_permission()){
            // Do not auto-open the all-files-access settings on every
            // launch/resume; only request when the user taps import
            // or a switch.
        }else {
            File camera_dir = new File (Environment.getExternalStorageDirectory().getAbsolutePath()+"/DCIM/Camera1");
            if (!camera_dir.exists()){
                camera_dir.mkdir();
            }
        }

        disable_switch.setChecked(isFlagFileSet("disable.jpg"));

        File play_sound_file = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/no-silent.jpg");
        play_sound_switch.setChecked(play_sound_file.exists());

        File disable_toast_file = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/no_toast.jpg");
        disable_toast_switch.setChecked(disable_toast_file.exists());

        if (mic_audio_switch != null) {
            mic_audio_switch.setChecked(isFlagFileSet("mic-audio.jpg"));
        }


    }


}



