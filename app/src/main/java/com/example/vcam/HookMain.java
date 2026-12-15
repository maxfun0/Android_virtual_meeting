package com.example.vcam;


import android.Manifest;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.InputConfiguration;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class HookMain implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    public static volatile String modulePath = null;

    @Override
    public void initZygote(IXposedHookZygoteInit.StartupParam startupParam) {
        if (startupParam != null) {
            modulePath = startupParam.modulePath;
        }
    }

    public static Surface mSurface;
    public static SurfaceTexture mSurfacetexture;
    public static MediaPlayer mMediaPlayer;
    public static SurfaceTexture fake_SurfaceTexture;
    public static Camera origin_preview_camera;

    public static Camera camera_onPreviewFrame;
    public static Camera start_preview_camera;
    public static volatile byte[] data_buffer = {0};
    public static byte[] input;
    public static int mhight;
    public static int mwidth;
    public static boolean is_someone_playing;
    public static boolean is_hooked;
    public static VideoToFrames hw_decode_obj;
    public static VideoToFrames c2_hw_decode_obj;
    public static VideoToFrames c2_hw_decode_obj_1;
    public static SurfaceTexture c1_fake_texture;
    public static Surface c1_fake_surface;
    public static SurfaceHolder ori_holder;
    public static MediaPlayer mplayer1;
    public static Camera mcamera1;
    public int imageReaderFormat = 0;
    public static boolean is_first_hook_build = true;

    public static int onemhight;
    public static int onemwidth;
    public static Class camera_callback_calss;

    public static String video_path = "/storage/emulated/0/DCIM/Camera1/";

    public static Surface c2_preview_Surfcae;
    public static Surface c2_preview_Surfcae_1;
    public static Surface c2_reader_Surfcae;
    public static Surface c2_reader_Surfcae_1;
    public static MediaPlayer c2_player;
    public static MediaPlayer c2_player_1;
    // Real device orientation recorded before spoofing:
    // 0 = portrait, 1 = landscape matching the spoofed +x direction,
    // 2 = opposite landscape (real x negative, 180 degrees from spoof).
    private static volatile int deviceOrientation = 0;
    private static PreviewRotator previewRotator0;
    private static PreviewRotator previewRotator1;
    // Single preview-scan loop per process; onResume only updates
    // which Activity it scans, it must not start another loop.
    private static java.lang.ref.WeakReference<android.app.Activity> previewScanActivity;
    private static boolean previewScanRunning = false;
    public static Surface c2_virtual_surface;
    public static SurfaceTexture c2_virtual_surfaceTexture;
    public boolean need_recreate;
    public static CameraDevice.StateCallback c2_state_cb;
    public static CaptureRequest.Builder c2_builder;
    public static SessionConfiguration fake_sessionConfiguration;
    public static SessionConfiguration sessionConfiguration;
    public static OutputConfiguration outputConfiguration;
    public boolean need_to_show_toast = true;

    public static int c2_ori_width = 1280;
    public static int c2_ori_height = 720;

    // Surfaces already being fed, so process_camera2_play() can be
    // called from both build() and addTarget() without restarting
    // the decoder / MediaPlayer every time.
    private static Surface reader0Decoding = null;
    private static Surface reader1Decoding = null;
    private static Surface preview0Playing = null;
    private static Surface preview1Playing = null;
    // All ImageReader surfaces seen, not just the first two.
    private static final java.util.List<Surface> c2_reader_surfaces =
            java.util.Collections.synchronizedList(new ArrayList<Surface>());
    private static final Map<Surface, VideoToFrames> readerDecoders =
            java.util.Collections.synchronizedMap(new HashMap<Surface, VideoToFrames>());

    public static Class c2_state_callback;
    public Context toast_content;

    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Exception {
        // Mic injection: feed virtual.mp4 audio into AudioRecord.read()
        // Enable by creating mic-audio.jpg in Camera1/ dir.
        if (!BuildConfig.APPLICATION_ID.equals(lpparam.packageName)) {
            AudioInjector.loadNativeOnce(modulePath, lpparam.packageName);
        }
        hookAudioRecord(lpparam.classLoader);

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "setPreviewTexture", SurfaceTexture.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                File file = new File(video_path + "virtual.mp4");
                if (file.exists()) {
                    File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                    if (control_file.exists()){
                        return;
                    }
                    if (is_hooked) {
                        is_hooked = false;
                        return;
                    }
                    if (param.args[0] == null) {
                        return;
                    }
                    if (param.args[0].equals(c1_fake_texture)) {
                        return;
                    }
                    if (origin_preview_camera != null && origin_preview_camera.equals(param.thisObject)) {
                        param.args[0] = fake_SurfaceTexture;
                        
                        return;
                    } else {
                        
                    }

                    origin_preview_camera = (Camera) param.thisObject;
                    mSurfacetexture = (SurfaceTexture) param.args[0];
                    if (fake_SurfaceTexture == null) {
                        fake_SurfaceTexture = new SurfaceTexture(10);
                    } else {
                        fake_SurfaceTexture.release();
                        fake_SurfaceTexture = new SurfaceTexture(10);
                    }
                    param.args[0] = fake_SurfaceTexture;
                } else {
                    File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                    need_to_show_toast = !toast_control.exists();
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.camera2.CameraManager", lpparam.classLoader, "openCamera", String.class, CameraDevice.StateCallback.class, Handler.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (param.args[1] == null) {
                    return;
                }
                if (param.args[1].equals(c2_state_cb)) {
                    return;
                }
                c2_state_cb = (CameraDevice.StateCallback) param.args[1];
                c2_state_callback = param.args[1].getClass();
                File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                if (control_file.exists()) {
                    return;
                }
                File file = new File(video_path + "virtual.mp4");
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (!file.exists()) {
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    return;
                }
                
                is_first_hook_build = true;
                process_camera2_init(c2_state_callback);
            }
        });


        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            XposedHelpers.findAndHookMethod("android.hardware.camera2.CameraManager", lpparam.classLoader, "openCamera", String.class, Executor.class, CameraDevice.StateCallback.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.args[2] == null) {
                        return;
                    }
                    if (param.args[2].equals(c2_state_cb)) {
                        return;
                    }
                    c2_state_cb = (CameraDevice.StateCallback) param.args[2];
                    File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                    if (control_file.exists()) {
                        return;
                    }
                    File file = new File(video_path + "virtual.mp4");
                    File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                    need_to_show_toast = !toast_control.exists();
                    if (!file.exists()) {
                        if (toast_content != null && need_to_show_toast) {
                            try {
                                Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                            } catch (Exception ee) {
                                
                            }
                        }
                        return;
                    }
                    c2_state_callback = param.args[2].getClass();
                    
                    is_first_hook_build = true;
                    process_camera2_init(c2_state_callback);
                }
            });
        }


        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "setPreviewCallbackWithBuffer", Camera.PreviewCallback.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args[0] != null) {
                    process_callback(param);
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "addCallbackBuffer", byte[].class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args[0] != null) {
                    param.args[0] = new byte[((byte[]) param.args[0]).length];
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "setPreviewCallback", Camera.PreviewCallback.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args[0] != null) {
                    process_callback(param);
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "setOneShotPreviewCallback", Camera.PreviewCallback.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args[0] != null) {
                    process_callback(param);
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "takePicture", Camera.ShutterCallback.class, Camera.PictureCallback.class, Camera.PictureCallback.class, Camera.PictureCallback.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                
                if (param.args[1] != null) {
                    process_a_shot_YUV(param);
                }

                if (param.args[3] != null) {
                    process_a_shot_jpeg(param, 3);
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.media.MediaRecorder", lpparam.classLoader, "setCamera", Camera.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                super.beforeHookedMethod(param);
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                
                if (toast_content != null && need_to_show_toast) {
                    try {
                        Toast.makeText(toast_content, "应用：" + lpparam.appInfo.name + "(" + lpparam.packageName + ")" + "触发了录像，但目前无法拦截", Toast.LENGTH_SHORT).show();
                    }catch (Exception ee){
                        
                    }
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.app.Instrumentation", lpparam.classLoader, "callApplicationOnCreate", Application.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                super.afterHookedMethod(param);
                if (param.args[0] instanceof Application) {
                    try {
                        toast_content = ((Application) param.args[0]).getApplicationContext();
                        AudioInjector.initContext(toast_content);
                    } catch (Exception ee) {
                        
                    }
                    File force_private = new File(Environment.getExternalStorageDirectory().getAbsolutePath() + "/DCIM/Camera1/private_dir.jpg");
                    if (toast_content != null) {//后半段用于强制私有目录
                        int auth_statue = 0;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            try {
                                auth_statue += (toast_content.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) + 1);
                            } catch (Exception ee) {
                                
                            }
                            try {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    auth_statue += (toast_content.checkSelfPermission(Manifest.permission.MANAGE_EXTERNAL_STORAGE) + 1);
                                }
                            } catch (Exception ee) {
                                
                            }
                        }else {
                            if (toast_content.checkCallingPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED ){
                                auth_statue = 2;
                            }
                        }
                        //权限判断完毕
                        if (auth_statue < 1 || force_private.exists()) {
                            File shown_file = new File(toast_content.getExternalFilesDir(null).getAbsolutePath() + "/Camera1/");
                            if ((!shown_file.isDirectory()) && shown_file.exists()) {
                                shown_file.delete();
                            }
                            if (!shown_file.exists()) {
                                shown_file.mkdir();
                            }
                            shown_file = new File(toast_content.getExternalFilesDir(null).getAbsolutePath() + "/Camera1/" + "has_shown");
                            File toast_force_file = new File(Environment.getExternalStorageDirectory().getPath()+ "/DCIM/Camera1/force_show.jpg");
                            if ((!lpparam.packageName.equals(BuildConfig.APPLICATION_ID)) && ((!shown_file.exists()) || toast_force_file.exists())) {
                                try {
                                    Toast.makeText(toast_content, lpparam.packageName+"未授予读取本地目录权限，请检查权限\nCamera1目前重定向为 " + toast_content.getExternalFilesDir(null).getAbsolutePath() + "/Camera1/", Toast.LENGTH_SHORT).show();
                                    FileOutputStream fos = new FileOutputStream(toast_content.getExternalFilesDir(null).getAbsolutePath() + "/Camera1/" + "has_shown");
                                    String info = "shown";
                                    fos.write(info.getBytes());
                                    fos.flush();
                                    fos.close();
                                } catch (Exception e) {
                                    
                                }
                            }
                            video_path = toast_content.getExternalFilesDir(null).getAbsolutePath() + "/Camera1/";
                        }else {
                            video_path = Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/";
                        }
                    } else {
                        video_path = Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/";
                        File uni_DCIM_path = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/");
                        if (uni_DCIM_path.canWrite()) {
                            File uni_Camera1_path = new File(video_path);
                            if (!uni_Camera1_path.exists()) {
                                uni_Camera1_path.mkdir();
                            }
                        }
                    }
                    syncFromModuleAsync(lpparam.packageName);
                    try {
                        BroadcastReceiver pushReceiver = new BroadcastReceiver() {
                            @Override public void onReceive(Context c, Intent i) {
                                
                                syncFromModuleAsync(lpparam.packageName);
                            }
                        };
                        IntentFilter filter = new IntentFilter("com.example.vcam.PUSH_MATERIAL");
                        if (Build.VERSION.SDK_INT >= 33) {
                            toast_content.registerReceiver(pushReceiver, filter, 2); // RECEIVER_EXPORTED
                        } else {
                            toast_content.registerReceiver(pushReceiver, filter);
                        }
                    } catch (Throwable th) {
                        
                    }
                }
            }
        });

        // Material sync is triggered from callApplicationOnCreate above
        // via syncFromModuleAsync(); see that method.

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "startPreview", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                File file = new File(video_path + "virtual.mp4");
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (!file.exists()) {
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    return;
                }
                File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                if (control_file.exists()) {
                    return;
                }
                is_someone_playing = false;
                AudioInjector.seekToStart();
                start_preview_camera = (Camera) param.thisObject;
                if (ori_holder != null) {

                    if (mplayer1 == null) {
                        mplayer1 = new MediaPlayer();
                    } else {
                        mplayer1.release();
                        mplayer1 = null;
                        mplayer1 = new MediaPlayer();
                    }
                    if (!ori_holder.getSurface().isValid() || ori_holder == null) {
                        return;
                    }
                    mplayer1.setSurface(ori_holder.getSurface());
                    File sfile = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no-silent.jpg");
                    if (!(sfile.exists() && (!is_someone_playing))) {
                        mplayer1.setVolume(0, 0);
                        is_someone_playing = false;
                    } else {
                        is_someone_playing = true;
                    }
                    mplayer1.setLooping(true);

                    mplayer1.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                        @Override
                        public void onPrepared(MediaPlayer mp) {
                            mplayer1.start();
                        }
                    });

                    try {
                        mplayer1.setDataSource(video_path + "virtual.mp4");
                        mplayer1.prepare();
                    } catch (IOException e) {
                        
                    }
                }


                if (mSurfacetexture != null) {
                    if (mSurface == null) {
                        mSurface = new Surface(mSurfacetexture);
                    } else {
                        mSurface.release();
                        mSurface = new Surface(mSurfacetexture);
                    }

                    if (mMediaPlayer == null) {
                        mMediaPlayer = new MediaPlayer();
                    } else {
                        mMediaPlayer.release();
                        mMediaPlayer = new MediaPlayer();
                    }

                    mMediaPlayer.setSurface(mSurface);

                    File sfile = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no-silent.jpg");
                    if (!(sfile.exists() && (!is_someone_playing))) {
                        mMediaPlayer.setVolume(0, 0);
                        is_someone_playing = false;
                    } else {
                        is_someone_playing = true;
                    }
                    mMediaPlayer.setLooping(true);

                    mMediaPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                        @Override
                        public void onPrepared(MediaPlayer mp) {
                            mMediaPlayer.start();
                        }
                    });

                    try {
                        mMediaPlayer.setDataSource(video_path + "virtual.mp4");
                        mMediaPlayer.prepare();
                    } catch (IOException e) {
                        
                    }
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "setPreviewDisplay", SurfaceHolder.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                
                File file = new File(video_path + "virtual.mp4");
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (!file.exists()) {
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    return;
                }
                File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                if (control_file.exists()) {
                    return;
                }
                mcamera1 = (Camera) param.thisObject;
                ori_holder = (SurfaceHolder) param.args[0];
                if (c1_fake_texture == null) {
                    c1_fake_texture = new SurfaceTexture(11);
                } else {
                    c1_fake_texture.release();
                    c1_fake_texture = null;
                    c1_fake_texture = new SurfaceTexture(11);
                }

                if (c1_fake_surface == null) {
                    c1_fake_surface = new Surface(c1_fake_texture);
                } else {
                    c1_fake_surface.release();
                    c1_fake_surface = null;
                    c1_fake_surface = new Surface(c1_fake_texture);
                }
                is_hooked = true;
                mcamera1.setPreviewTexture(c1_fake_texture);
                param.setResult(null);
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.camera2.CaptureRequest.Builder", lpparam.classLoader, "addTarget", Surface.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {

                if (param.args[0] == null) {
                    return;
                }
                if (param.thisObject == null) {
                    return;
                }
                File file = new File(video_path + "virtual.mp4");
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (!file.exists()) {
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    return;
                }
                if (param.args[0].equals(c2_virtual_surface)) {
                    return;
                }
                File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                if (control_file.exists()) {
                    return;
                }
                String surfaceInfo = param.args[0].toString();
                if (surfaceInfo.contains("Surface(name=null)")) {
                    if (c2_reader_Surfcae == null) {
                        c2_reader_Surfcae = (Surface) param.args[0];
                    } else {
                        if ((!c2_reader_Surfcae.equals(param.args[0])) && c2_reader_Surfcae_1 == null) {
                            c2_reader_Surfcae_1 = (Surface) param.args[0];
                        }
                    }
                } else {
                    if (c2_preview_Surfcae == null) {
                        c2_preview_Surfcae = (Surface) param.args[0];
                    } else {
                        if ((!c2_preview_Surfcae.equals(param.args[0])) && c2_preview_Surfcae_1 == null) {
                            c2_preview_Surfcae_1 = (Surface) param.args[0];
                        }
                    }
                }
                
                param.args[0] = c2_virtual_surface;
                // The reader/preview surface may arrive AFTER the first
                // build() already ran process_camera2_play() with all
                // surfaces still null (that run logs "完全执行" but starts
                // no decoder, and the build() gate then blocks re-runs).
                // So trigger play here too; it is guarded to start each
                // surface only once.
                try { process_camera2_play(); } catch (Throwable t) {
                    
                }

            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.camera2.CaptureRequest.Builder", lpparam.classLoader, "removeTarget", Surface.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {

                if (param.args[0] == null) {
                    return;
                }
                if (param.thisObject == null) {
                    return;
                }
                File file = new File(video_path + "virtual.mp4");
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (!file.exists()) {
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    return;
                }
                File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                if (control_file.exists()) {
                    return;
                }
                Surface rm_surf = (Surface) param.args[0];
                if (rm_surf.equals(c2_preview_Surfcae)) {
                    c2_preview_Surfcae = null;
                }
                if (rm_surf.equals(c2_preview_Surfcae_1)) {
                    c2_preview_Surfcae_1 = null;
                }
                if (rm_surf.equals(c2_reader_Surfcae_1)) {
                    c2_reader_Surfcae_1 = null;
                }
                if (rm_surf.equals(c2_reader_Surfcae)) {
                    c2_reader_Surfcae = null;
                }

                
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.camera2.CaptureRequest.Builder", lpparam.classLoader, "build", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (param.thisObject == null) {
                    return;
                }
                // NOTE: do NOT early-return when this Builder was seen
                // before. Tencent may build a request before addTarget()
                // has recorded the reader surface; the first play() then
                // starts nothing, and a gate here would block every later
                // build from ever starting the decoder. process_camera2_play()
                // is now guarded per-surface, so re-running it is cheap.
                c2_builder = (CaptureRequest.Builder) param.thisObject;
                File file = new File(video_path + "virtual.mp4");
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (!file.exists() && need_to_show_toast) {
                    if (toast_content != null) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + lpparam.packageName + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    return;
                }

                File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                if (control_file.exists()) {
                    return;
                }
                
                process_camera2_play();
            }
        });

/*        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "stopPreview", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.thisObject.equals(HookMain.origin_preview_camera) || param.thisObject.equals(HookMain.camera_onPreviewFrame) || param.thisObject.equals(HookMain.mcamera1)) {
                    if (hw_decode_obj != null) {
                        hw_decode_obj.stopDecode();
                    }
                    if (mplayer1 != null) {
                        mplayer1.release();
                        mplayer1 = null;
                    }
                    if (mMediaPlayer != null) {
                        mMediaPlayer.release();
                        mMediaPlayer = null;
                    }
                    is_someone_playing = false;

                    
                }
            }
        });*/

        XposedHelpers.findAndHookMethod("android.media.ImageReader", lpparam.classLoader, "newInstance", int.class, int.class, int.class, int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                
                c2_ori_width = (int) param.args[0];
                c2_ori_height = (int) param.args[1];
                imageReaderFormat = (int) param.args[2];
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (toast_content != null && need_to_show_toast) {
                    try {
                    } catch (Exception e) {
                        
                    }
                }
            }
        });


        // Remember reader surfaces directly from ImageReader.getSurface(),
        // instead of only guessing from addTarget() surface names.
        // Tencent may add the reader target before/after build(), or use
        // more than one reader; this is the reliable source.
        try {
            XposedHelpers.findAndHookMethod("android.media.ImageReader", lpparam.classLoader, "getSurface", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (r instanceof Surface) {
                            Surface s = (Surface) r;
                            boolean isNew = false;
                            synchronized (c2_reader_surfaces) {
                                if (!c2_reader_surfaces.contains(s)) {
                                    c2_reader_surfaces.add(s);
                                    isNew = true;
                                }
                            }
                            if (c2_reader_Surfcae == null) {
                                c2_reader_Surfcae = s; isNew = true;
                            } else if (!c2_reader_Surfcae.equals(s) && c2_reader_Surfcae_1 == null) {
                                c2_reader_Surfcae_1 = s; isNew = true;
                            }
                            if (isNew) {
                                
                                try { process_camera2_play(); } catch (Throwable t) {
                                    
                                }
                            }
                        }
                    } catch (Throwable t) {
                        
                    }
                }
            });
        } catch (Throwable t) {
            
        }

        XposedHelpers.findAndHookMethod("android.hardware.camera2.CameraCaptureSession.CaptureCallback", lpparam.classLoader, "onCaptureFailed", CameraCaptureSession.class, CaptureRequest.class, CaptureFailure.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        

                    }
                });
    }

    // ---- Mic injection: hook AudioRecord.read() (depth-guarded afterHookedMethod) ----
    private void hookAudioRecord(final ClassLoader cl) {
        hookSensorLandscape(cl);
        hookPreviewViewRotation(cl);

        XC_MethodHook byteHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                AudioInjector.enterJavaRead();
            }
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (AudioInjector.exitJavaRead() != 0) return;
                if (!AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                int ret = (int) param.getResult();
                if (ret <= 0) return;
                try {
                    int sr = (int) XposedHelpers.callMethod(param.thisObject, "getSampleRate");
                    int ch = (int) XposedHelpers.callMethod(param.thisObject, "getChannelCount");
                    AudioInjector.ensureStarted(sr, ch);
                    byte[] buf = (byte[]) param.args[0];
                    int off = (int) param.args[1];
                    AudioInjector.fillBytes(buf, off, ret);
                    AudioInjector.logFirstRead("AudioRecord(byte[])", sr, ch, ret);
                } catch (Throwable ignored) {
                }
            }
        };

        XC_MethodHook shortHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                AudioInjector.enterJavaRead();
            }
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (AudioInjector.exitJavaRead() != 0) return;
                if (!AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                int ret = (int) param.getResult();
                if (ret <= 0) return;
                try {
                    int sr = (int) XposedHelpers.callMethod(param.thisObject, "getSampleRate");
                    int ch = (int) XposedHelpers.callMethod(param.thisObject, "getChannelCount");
                    AudioInjector.ensureStarted(sr, ch);
                    short[] buf = (short[]) param.args[0];
                    int off = (int) param.args[1];
                    AudioInjector.fillShorts(buf, off, ret);
                    AudioInjector.logFirstRead("AudioRecord(short[])", sr, ch, ret * 2);
                } catch (Throwable ignored) {
                }
            }
        };

        XC_MethodHook floatHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                AudioInjector.enterJavaRead();
            }
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (AudioInjector.exitJavaRead() != 0) return;
                if (!AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                int ret = (int) param.getResult();
                if (ret <= 0) return;
                try {
                    int sr = (int) XposedHelpers.callMethod(param.thisObject, "getSampleRate");
                    int ch = (int) XposedHelpers.callMethod(param.thisObject, "getChannelCount");
                    AudioInjector.ensureStarted(sr, ch);
                    float[] buf = (float[]) param.args[0];
                    int off = (int) param.args[1];
                    AudioInjector.fillFloats(buf, off, ret);
                    AudioInjector.logFirstRead("AudioRecord(float[])", sr, ch, ret * 4);
                } catch (Throwable ignored) {
                }
            }
        };

        XC_MethodHook byteBufferHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                AudioInjector.enterJavaRead();
            }
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (AudioInjector.exitJavaRead() != 0) return;
                if (!AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                int ret = (int) param.getResult();
                if (ret <= 0) return;
                try {
                    int sr = (int) XposedHelpers.callMethod(param.thisObject, "getSampleRate");
                    int ch = (int) XposedHelpers.callMethod(param.thisObject, "getChannelCount");
                    AudioInjector.ensureStarted(sr, ch);
                    java.nio.ByteBuffer buf = (java.nio.ByteBuffer) param.args[0];
                    AudioInjector.fillByteBuffer(buf, ret);
                    AudioInjector.logFirstRead("AudioRecord(ByteBuffer)", sr, ch, ret);
                } catch (Throwable ignored) {
                }
            }
        };

        try { XposedHelpers.findAndHookMethod("android.media.AudioRecord", cl, "read", byte[].class, int.class, int.class, byteHook); } catch (Throwable ignored) {}
        try { XposedHelpers.findAndHookMethod("android.media.AudioRecord", cl, "read", byte[].class, int.class, int.class, int.class, byteHook); } catch (Throwable ignored) {}
        try { XposedHelpers.findAndHookMethod("android.media.AudioRecord", cl, "read", short[].class, int.class, int.class, shortHook); } catch (Throwable ignored) {}
        try { XposedHelpers.findAndHookMethod("android.media.AudioRecord", cl, "read", short[].class, int.class, int.class, int.class, shortHook); } catch (Throwable ignored) {}
        try { XposedHelpers.findAndHookMethod("android.media.AudioRecord", cl, "read", float[].class, int.class, int.class, int.class, floatHook); } catch (Throwable ignored) {}
        try { XposedHelpers.findAndHookMethod("android.media.AudioRecord", cl, "read", java.nio.ByteBuffer.class, int.class, byteBufferHook); } catch (Throwable ignored) {}
        try { XposedHelpers.findAndHookMethod("android.media.AudioRecord", cl, "read", java.nio.ByteBuffer.class, int.class, int.class, byteBufferHook); } catch (Throwable ignored) {}
    }


    // ---- Material sync from module app (ContentProvider) ----
    private static final java.util.Set<String> reportedKeys =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());








    // UI landscape did not fix peer direction: Tencent likely reads
    // accelerometer/gravity to signal stream rotation. Spoof sensor
    // values as landscape (gravity along +x) without modifying video.
    private void hookSensorLandscape(ClassLoader cl) {
        try {
            File flag = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/sensor_land.jpg");
            if (!flag.exists()) return;
            // Wrap listeners at registration: modify accel/gravity events
            // before Tencent's listener sees them.
            XC_MethodHook wrap = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length == 0) return;
                        final Object orig = param.args[0];
                        if (orig == null || orig instanceof android.hardware.SensorEventListener
                                && orig.getClass().getName().startsWith("com.example.vcam")) return;
                        if (!(orig instanceof android.hardware.SensorEventListener)) return;
                        // Selective spoof: only OrientationEventListener.
                        // Spoofing SensorOrientationController alone left
                        // local preview sideways, so roles are swapped.
                        if (!orig.getClass().getName().contains("SensorOrientationController")) return;
                        final android.hardware.SensorEventListener listener =
                                (android.hardware.SensorEventListener) orig;
                        param.args[0] = new android.hardware.SensorEventListener() {
                            @Override public void onSensorChanged(android.hardware.SensorEvent e) {
                                try {
                                    int type = e.sensor.getType();
                                    if ((type == android.hardware.Sensor.TYPE_ACCELEROMETER
                                            || type == android.hardware.Sensor.TYPE_GRAVITY)
                                            && e.values.length >= 3) {
                                        // Record real orientation before
                                        // spoofing, for preview compensation.
                                        // Hysteresis: only switch when one
                                        // axis clearly dominates, so a flat
                                        // phone or a 45-degree tilt does not
                                        // flip the preview back and forth.
                                        float ax = Math.abs(e.values[0]);
                                        float ay = Math.abs(e.values[1]);
                                        if (ay > 4f && ay > ax * 1.3f) {
                                            deviceOrientation = 0;
                                        } else if (ax > 4f && ax > ay * 1.3f) {
                                            deviceOrientation = e.values[0] >= 0 ? 1 : 2;
                                        }
                                        e.values[0] = 9.81f;
                                        e.values[1] = 0f;
                                        e.values[2] = 0f;
                                    }
                                } catch (Throwable ignored) {}
                                listener.onSensorChanged(e);
                            }
                            @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) {
                                listener.onAccuracyChanged(s, a);
                            }
                        };
                    } catch (Throwable ignored) {}
                }
            };
            try {
                XposedHelpers.findAndHookMethod("android.hardware.SensorManager", cl,
                        "registerListener", android.hardware.SensorEventListener.class,
                        android.hardware.Sensor.class, int.class, wrap);
            } catch (Throwable ignored) {}
            try {
                XposedHelpers.findAndHookMethod("android.hardware.SensorManager", cl,
                        "registerListener", android.hardware.SensorEventListener.class,
                        android.hardware.Sensor.class, int.class, android.os.Handler.class, wrap);
            } catch (Throwable ignored) {}
            try {
                XposedHelpers.findAndHookMethod("android.hardware.SensorManager", cl,
                        "registerListener", android.hardware.SensorEventListener.class,
                        android.hardware.Sensor.class, int.class, int.class, wrap);
            } catch (Throwable ignored) {}
            try {
                XposedHelpers.findAndHookMethod("android.hardware.SensorManager", cl,
                        "registerListener", android.hardware.SensorEventListener.class,
                        android.hardware.Sensor.class, int.class, int.class,
                        android.os.Handler.class, wrap);
            } catch (Throwable ignored) {}
            
        } catch (Throwable th) {
            
        }
    }



    // Only one reader surface feeds both send and local preview;
    // Tencent renders preview rotated from the spoofed sensor.
    // Actively counter-rotate the preview view itself.
    private void hookPreviewViewRotation(ClassLoader cl) {
        try {
            File flag = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/sensor_land.jpg");
            if (!flag.exists()) return;
            XC_MethodHook scan = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    previewScanActivity = new java.lang.ref.WeakReference<>(
                            (android.app.Activity) param.thisObject);
                    if (previewScanRunning) return;
                    previewScanRunning = true;
                    final android.os.Handler h =
                            new android.os.Handler(android.os.Looper.getMainLooper());
                    // Keep scanning: toggling camera recreates the
                    // preview view, one-shot delays miss it. One loop
                    // only: starting one per onResume would stack up
                    // a new tree traversal every second each time the
                    // user switches apps and back.
                    final Runnable[] loop = new Runnable[1];
                    loop[0] = () -> {
                        h.postDelayed(loop[0], 1000);
                        try {
                            android.app.Activity a = previewScanActivity == null
                                    ? null : previewScanActivity.get();
                            if (a == null || a.isFinishing() || a.isDestroyed()) return;
                            android.view.View root = a.getWindow().getDecorView();
                            java.util.List<android.view.View> views = new java.util.ArrayList<>();
                            collectPreviewViews(root, views);
                            android.view.View best = null;
                            long bestArea = 0;
                            for (android.view.View v : views) {
                                if (!v.isShown()) continue;
                                long area = (long) v.getWidth() * v.getHeight();
                                if (area > bestArea) { bestArea = area; best = v; }
                            }
                            // Only touch the view when something drifted,
                            // so the per-second scan does not invalidate
                            // the preview every tick.
                            // Portrait: counter-rotate and enlarge.
                            // Landscape matching the spoofed +x: Tencent
                            // already renders it upright, leave it alone.
                            // Opposite landscape: rendered 180 degrees
                            // off, rotate the view half a turn.
                            float wantRotation = deviceOrientation == 0 ? -90f
                                    : deviceOrientation == 2 ? 180f : 0f;
                            float wantScale = deviceOrientation == 0 ? 1.7f : 1f;
                            if (best != null && best.getWidth() > 0
                                    && (best.getRotation() != wantRotation
                                            || best.getScaleX() != wantScale
                                            || best.getScaleY() != wantScale
                                            || best.getPivotX() != best.getWidth() / 2f
                                            || best.getPivotY() != best.getHeight() / 2f)) {
                                best.setPivotX(best.getWidth() / 2f);
                                best.setPivotY(best.getHeight() / 2f);
                                best.setRotation(wantRotation);
                                best.setScaleX(wantScale);
                                best.setScaleY(wantScale);
                            }
                        } catch (Throwable ignored) {}
                    };
                    h.postDelayed(loop[0], 500);
                }
            };
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onResume", scan);
        } catch (Throwable ignored) {}
    }

    private void collectPreviewViews(android.view.View v, java.util.List<android.view.View> out) {
        if (v instanceof android.view.TextureView || v instanceof android.view.SurfaceView) {
            out.add(v);
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectPreviewViews(g.getChildAt(i), out);
            }
        }
    }

    private void diagReport(ClassLoader cl, String msg) {
        try {
            android.app.Application app = (android.app.Application)
                    XposedHelpers.callStaticMethod(
                            XposedHelpers.findClass("android.app.ActivityThread", cl),
                            "currentApplication");
            if (app != null) app.getContentResolver().call(
                    android.net.Uri.parse("content://com.example.vcam.out"),
                    "diag", msg, null);
        } catch (Throwable ignored) {}
    }

    private void syncFromModuleAsync(final String pkg) {
        if (toast_content == null || pkg == null || pkg.equals(BuildConfig.APPLICATION_ID)) {
            return;
        }
        // Only the main process syncs. Tencent also runs wemeet.web and
        // xg_vip_service processes; letting all of them copy at once
        // races on the same tmp/dest file and can land a 0B file
        // (seen in hakimi's log at 21:56).
        String proc = null;
        try {
            proc = android.app.Application.getProcessName();
        } catch (Throwable ignored) {}
        if (proc != null && !proc.equals(pkg)) {
            
            return;
        }
        
        new Thread(() -> {
            try {
                syncOneFromModule("virtual.mp4");
                syncOneFromModule("1000.bmp");
                syncOneFromModule("mic-audio.jpg");
            } catch (Throwable th) {
                
            }
        }, "vcam-sync").start();
    }

    private void syncOneFromModule(String name) {
        try {
            Uri uri = Uri.parse("content://com.example.vcam.out/" + name);
            long remoteSize = -1;
            try (Cursor c = toast_content.getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.SIZE);
                    if (idx >= 0) remoteSize = c.getLong(idx);
                }
            }
            if (remoteSize <= 0) {
                
                return;
            }
            // Internal private dir, like hakimi's landed path
            // /data/user/0/<pkg>/files/Camera1 -- writable by the
            // target process itself, no storage permission needed.
            File dir = new File(toast_content.getFilesDir(), "Camera1");
            if (!dir.exists()) dir.mkdirs();
            File dest = new File(dir, name);
            if (dest.exists() && dest.length() == remoteSize) {
                video_path = dir.getAbsolutePath() + "/";
                
                
                return;
            }
            File tmp = new File(dir, name + "." + android.os.Process.myPid() + ".tmp");
            try (InputStream in = toast_content.getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                if (in == null) throw new IOException("openInputStream null");
                byte[] buf = new byte[1024 * 256];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            }
            if (tmp.length() != remoteSize) {
                tmp.delete();
                throw new IOException("size mismatch tmp=" + tmp.length() + " remote=" + remoteSize);
            }
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) throw new IOException("rename failed");
            video_path = dir.getAbsolutePath() + "/";
            
            
        } catch (Throwable th) {
            
        }
    }


    private static volatile long lastDisableCheck = 0;
    private static volatile boolean lastDisableValue = false;
    static boolean isModuleDisabled() {
        long now = System.currentTimeMillis();
        if (now - lastDisableCheck < 1000) return lastDisableValue;
        lastDisableCheck = now;
        try {
            lastDisableValue = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/disable.jpg").exists();
        } catch (Throwable th) {
            lastDisableValue = false;
        }
        return lastDisableValue;
    }

    private void stopAllPlayers() {
        try { if (c2_hw_decode_obj != null) { c2_hw_decode_obj.stopDecode(); c2_hw_decode_obj = null; } } catch (Throwable ignored) {}
        try { if (c2_hw_decode_obj_1 != null) { c2_hw_decode_obj_1.stopDecode(); c2_hw_decode_obj_1 = null; } } catch (Throwable ignored) {}
        synchronized (readerDecoders) {
            for (VideoToFrames v : readerDecoders.values()) {
                try { v.stopDecode(); } catch (Throwable ignored) {}
            }
            readerDecoders.clear();
        }
        try { if (c2_player != null) { c2_player.release(); c2_player = null; } } catch (Throwable ignored) {}
        try { if (c2_player_1 != null) { c2_player_1.release(); c2_player_1 = null; } } catch (Throwable ignored) {}
        reader0Decoding = null; reader1Decoding = null;
        preview0Playing = null; preview1Playing = null;
        if (previewRotator0 != null) { previewRotator0.stop(); previewRotator0 = null; }
        if (previewRotator1 != null) { previewRotator1.stop(); previewRotator1 = null; }
    }


    // Local preview only: sensor spoof makes Tencent rotate its
    // preview sideways while the sent stream is correct. Counter-
    // rotate preview frames with a decoder; reader (sent) surfaces
    // are untouched. Returns true if decoder preview started.
    private boolean startPreviewDecoder(Surface surf, boolean first) {
        try {
            File flag = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/sensor_land.jpg");
            if (!flag.exists() || surf == null) return false;
            File sfile = new File(Environment.getExternalStorageDirectory().getPath()
                    + "/DCIM/Camera1/no-silent.jpg");
            PreviewRotator r = new PreviewRotator(surf,
                    video_path + "virtual.mp4", !sfile.exists());
            r.start();
            if (first) previewRotator0 = r; else previewRotator1 = r;
            return true;
        } catch (Throwable th) {
            return false;
        }
    }

    private void process_camera2_play() {
        if (isModuleDisabled()) {
            if (reader0Decoding != null || preview0Playing != null) stopAllPlayers();
            return;
        }
        // build()/addTarget() can fire per capture request. If every
        // known surface is already being fed, return immediately:
        // no file IO, no logging (logd IPC per call visibly lags).
        boolean reader0Done = c2_reader_Surfcae == null || c2_reader_Surfcae.equals(reader0Decoding);
        boolean reader1Done = c2_reader_Surfcae_1 == null || c2_reader_Surfcae_1.equals(reader1Decoding);
        boolean preview0Done = c2_preview_Surfcae == null || c2_preview_Surfcae.equals(preview0Playing);
        boolean preview1Done = c2_preview_Surfcae_1 == null || c2_preview_Surfcae_1.equals(preview1Playing);
        boolean extraDone = true;
        synchronized (c2_reader_surfaces) {
            for (Surface s : c2_reader_surfaces) {
                if (s.equals(c2_reader_Surfcae) || s.equals(c2_reader_Surfcae_1)) continue;
                if (!readerDecoders.containsKey(s)) { extraDone = false; break; }
            }
        }
        if (reader0Done && reader1Done && preview0Done && preview1Done && extraDone
                && (reader0Decoding != null || preview0Playing != null)) {
            return;
        }
        // Sync runs on a background thread; if the material already
        // landed in the target's internal dir, decode from there even
        // if video_path still points at DCIM/Android-data.
        try {
            if (toast_content != null) {
                File internal = new File(toast_content.getFilesDir(), "Camera1/virtual.mp4");
                if (internal.exists() && internal.length() > 0) {
                    video_path = internal.getParentFile().getAbsolutePath() + "/";
                }
            }
        } catch (Throwable ignored) {}
        boolean newDecoderStarted = false;

        if (c2_reader_Surfcae != null && !c2_reader_Surfcae.equals(reader0Decoding)) {
            if (c2_hw_decode_obj != null) {
                c2_hw_decode_obj.stopDecode();
                c2_hw_decode_obj = null;
            }

            c2_hw_decode_obj = new VideoToFrames();
            try {
                if (imageReaderFormat == 256) {
                    c2_hw_decode_obj.setSaveFrames("null", OutputImageFormat.JPEG);
                } else {
                    c2_hw_decode_obj.setSaveFrames("null", OutputImageFormat.NV21);
                }
                c2_hw_decode_obj.set_surfcae(c2_reader_Surfcae);
                
                c2_hw_decode_obj.decode(video_path + "virtual.mp4");
                reader0Decoding = c2_reader_Surfcae;
                newDecoderStarted = true;
            } catch (Throwable throwable) {
                
            }
        }

        if (c2_reader_Surfcae_1 != null && !c2_reader_Surfcae_1.equals(reader1Decoding)) {
            if (c2_hw_decode_obj_1 != null) {
                c2_hw_decode_obj_1.stopDecode();
                c2_hw_decode_obj_1 = null;
            }

            c2_hw_decode_obj_1 = new VideoToFrames();
            try {
                if (imageReaderFormat == 256) {
                    c2_hw_decode_obj_1.setSaveFrames("null", OutputImageFormat.JPEG);
                } else {
                    c2_hw_decode_obj_1.setSaveFrames("null", OutputImageFormat.NV21);
                }
                c2_hw_decode_obj_1.set_surfcae(c2_reader_Surfcae_1);
                
                c2_hw_decode_obj_1.decode(video_path + "virtual.mp4");
                reader1Decoding = c2_reader_Surfcae_1;
                newDecoderStarted = true;
            } catch (Throwable throwable) {
                
            }
        }


        if (c2_preview_Surfcae != null && !c2_preview_Surfcae.equals(preview0Playing)) {
            if (c2_player == null) {
                c2_player = new MediaPlayer();
            } else {
                c2_player.release();
                c2_player = new MediaPlayer();
            }
            preview0Playing = c2_preview_Surfcae;
            boolean previewDec0 = startPreviewDecoder(c2_preview_Surfcae, true);
            if (!previewDec0) c2_player.setSurface(c2_preview_Surfcae);
            File sfile = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no-silent.jpg");
            if (!sfile.exists()) {
                c2_player.setVolume(0, 0);
            }
            c2_player.setLooping(true);

            try {
                c2_player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                    public void onPrepared(MediaPlayer mp) {
                        c2_player.start();
                    }
                });
                c2_player.setDataSource(video_path + "virtual.mp4");
                c2_player.prepareAsync();
            } catch (Exception e) {
                
            }
        }

        if (c2_preview_Surfcae_1 != null && !c2_preview_Surfcae_1.equals(preview1Playing)) {
            if (c2_player_1 == null) {
                c2_player_1 = new MediaPlayer();
            } else {
                c2_player_1.release();
                c2_player_1 = new MediaPlayer();
            }
            preview1Playing = c2_preview_Surfcae_1;
            boolean previewDec1 = startPreviewDecoder(c2_preview_Surfcae_1, false);
            if (!previewDec1) c2_player_1.setSurface(c2_preview_Surfcae_1);
            File sfile = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no-silent.jpg");
            if (!sfile.exists()) {
                c2_player_1.setVolume(0, 0);
            }
            c2_player_1.setLooping(true);

            try {
                c2_player_1.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                    public void onPrepared(MediaPlayer mp) {
                        c2_player_1.start();
                    }
                });
                c2_player_1.setDataSource(video_path + "virtual.mp4");
                c2_player_1.prepareAsync();
            } catch (Exception e) {
                
            }
        }
        // Feed any additional reader surfaces beyond the first two.
        synchronized (c2_reader_surfaces) {
            for (Surface s : c2_reader_surfaces) {
                if (s.equals(c2_reader_Surfcae) || s.equals(c2_reader_Surfcae_1)) continue;
                if (readerDecoders.containsKey(s)) continue;
                try {
                    VideoToFrames v = new VideoToFrames();
                    v.setSaveFrames("null", imageReaderFormat == 256
                            ? OutputImageFormat.JPEG : OutputImageFormat.NV21);
                    v.set_surfcae(s);
                    
                    v.decode(video_path + "virtual.mp4");
                    readerDecoders.put(s, v);
                    newDecoderStarted = true;
                } catch (Throwable th) {
                    
                }
            }
        }
        if (newDecoderStarted) {
            AudioInjector.seekToStart();
        }
    }

    private Surface create_virtual_surface() {
        if (need_recreate) {
            if (c2_virtual_surfaceTexture != null) {
                c2_virtual_surfaceTexture.release();
                c2_virtual_surfaceTexture = null;
            }
            if (c2_virtual_surface != null) {
                c2_virtual_surface.release();
                c2_virtual_surface = null;
            }
            c2_virtual_surfaceTexture = new SurfaceTexture(15);
            c2_virtual_surface = new Surface(c2_virtual_surfaceTexture);
            need_recreate = false;
        } else {
            if (c2_virtual_surface == null) {
                need_recreate = true;
                c2_virtual_surface = create_virtual_surface();
            }
        }
        
        return c2_virtual_surface;
    }

    private void process_camera2_init(Class hooked_class) {

        XposedHelpers.findAndHookMethod(hooked_class, "onOpened", CameraDevice.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                need_recreate = true;
                create_virtual_surface();
                if (c2_player != null) {
                    c2_player.stop();
                    c2_player.reset();
                    c2_player.release();
                    c2_player = null;
                }
                if (c2_hw_decode_obj_1 != null) {
                    c2_hw_decode_obj_1.stopDecode();
                    c2_hw_decode_obj_1 = null;
                }
                if (c2_hw_decode_obj != null) {
                    c2_hw_decode_obj.stopDecode();
                    c2_hw_decode_obj = null;
                }
                if (c2_player_1 != null) {
                    c2_player_1.stop();
                    c2_player_1.reset();
                    c2_player_1.release();
                    c2_player_1 = null;
                }
                c2_preview_Surfcae_1 = null;
                c2_reader_Surfcae_1 = null;
                c2_reader_Surfcae = null;
                c2_preview_Surfcae = null;
                reader0Decoding = null;
                reader1Decoding = null;
                synchronized (c2_reader_surfaces) { c2_reader_surfaces.clear(); }
                synchronized (readerDecoders) {
                    for (VideoToFrames v : readerDecoders.values()) {
                        try { v.stopDecode(); } catch (Throwable ignored) {}
                    }
                    readerDecoders.clear();
                }
                preview0Playing = null;
                preview1Playing = null;
                is_first_hook_build = true;
                

                File file = new File(video_path + "virtual.mp4");
                File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                need_to_show_toast = !toast_control.exists();
                if (!file.exists()) {
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "不存在替换视频\n" + toast_content.getPackageName() + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    return;
                }
                XposedHelpers.findAndHookMethod(param.args[0].getClass(), "createCaptureSession", List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                        if (paramd.args[0] != null && !isModuleDisabled()) {
                            
                            paramd.args[0] = Arrays.asList(c2_virtual_surface);
                            if (paramd.args[1] != null) {
                                process_camera2Session_callback((CameraCaptureSession.StateCallback) paramd.args[1]);
                            }
                        }
                    }
                });

/*                XposedHelpers.findAndHookMethod(param.args[0].getClass(), "close", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                        
                        if (c2_hw_decode_obj != null) {
                            c2_hw_decode_obj.stopDecode();
                            c2_hw_decode_obj = null;
                        }
                        if (c2_hw_decode_obj_1 != null) {
                            c2_hw_decode_obj_1.stopDecode();
                            c2_hw_decode_obj_1 = null;
                        }
                        if (c2_player != null) {
                            c2_player.release();
                            c2_player = null;
                        }
                        if (c2_player_1 != null){
                            c2_player_1.release();
                            c2_player_1 = null;
                        }
                        c2_preview_Surfcae_1 = null;
                        c2_reader_Surfcae_1 = null;
                        c2_reader_Surfcae = null;
                        c2_preview_Surfcae = null;
                        need_recreate = true;
                        is_first_hook_build= true;
                    }
                });*/

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    XposedHelpers.findAndHookMethod(param.args[0].getClass(), "createCaptureSessionByOutputConfigurations", List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            super.beforeHookedMethod(param);
                            if (param.args[0] != null && !isModuleDisabled()) {
                                outputConfiguration = new OutputConfiguration(c2_virtual_surface);
                                param.args[0] = Arrays.asList(outputConfiguration);

                                
                                if (param.args[1] != null) {
                                    process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[1]);
                                }
                            }
                        }
                    });
                }


                    XposedHelpers.findAndHookMethod(param.args[0].getClass(), "createConstrainedHighSpeedCaptureSession", List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            super.beforeHookedMethod(param);
                            if (param.args[0] != null && !isModuleDisabled()) {
                                param.args[0] = Arrays.asList(c2_virtual_surface);
                                
                                if (param.args[1] != null) {
                                    process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[1]);
                                }
                            }
                        }
                    });


                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    XposedHelpers.findAndHookMethod(param.args[0].getClass(), "createReprocessableCaptureSession", InputConfiguration.class, List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            super.beforeHookedMethod(param);
                            if (param.args[1] != null) {
                                param.args[1] = Arrays.asList(c2_virtual_surface);
                                
                                if (param.args[2] != null) {
                                    process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[2]);
                                }
                            }
                        }
                    });
                }


                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    XposedHelpers.findAndHookMethod(param.args[0].getClass(), "createReprocessableCaptureSessionByConfigurations", InputConfiguration.class, List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            super.beforeHookedMethod(param);
                            if (param.args[1] != null) {
                                outputConfiguration = new OutputConfiguration(c2_virtual_surface);
                                param.args[0] = Arrays.asList(outputConfiguration);
                                
                                if (param.args[2] != null) {
                                    process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[2]);
                                }
                            }
                        }
                    });
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    XposedHelpers.findAndHookMethod(param.args[0].getClass(), "createCaptureSession", SessionConfiguration.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                            super.beforeHookedMethod(param);
                            if (param.args[0] != null) {
                                
                                sessionConfiguration = (SessionConfiguration) param.args[0];
                                outputConfiguration = new OutputConfiguration(c2_virtual_surface);
                                fake_sessionConfiguration = new SessionConfiguration(sessionConfiguration.getSessionType(),
                                        Arrays.asList(outputConfiguration),
                                        sessionConfiguration.getExecutor(),
                                        sessionConfiguration.getStateCallback());
                                param.args[0] = fake_sessionConfiguration;
                                process_camera2Session_callback(sessionConfiguration.getStateCallback());
                            }
                        }
                    });
                }
            }
        });


        XposedHelpers.findAndHookMethod(hooked_class, "onError", CameraDevice.class, int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                
            }

        });


        XposedHelpers.findAndHookMethod(hooked_class, "onDisconnected", CameraDevice.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                
            }

        });


    }

    private void process_a_shot_jpeg(XC_MethodHook.MethodHookParam param, int index) {
        try {
            
        } catch (Exception eee) {
            

        }
        Class callback = param.args[index].getClass();

        XposedHelpers.findAndHookMethod(callback, "onPictureTaken", byte[].class, android.hardware.Camera.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                try {
                    Camera loaclcam = (Camera) paramd.args[1];
                    onemwidth = loaclcam.getParameters().getPreviewSize().width;
                    onemhight = loaclcam.getParameters().getPreviewSize().height;
                    
                    File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                    need_to_show_toast = !toast_control.exists();
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "发现拍照\n宽：" + onemwidth + "\n高：" + onemhight + "\n格式：JPEG", Toast.LENGTH_SHORT).show();
                        } catch (Exception e) {
                            
                        }
                    }
                    File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                    if (control_file.exists()) {
                        return;
                    }

                    Bitmap pict = getBMP(video_path + "1000.bmp");
                    ByteArrayOutputStream temp_array = new ByteArrayOutputStream();
                    pict.compress(Bitmap.CompressFormat.JPEG, 100, temp_array);
                    byte[] jpeg_data = temp_array.toByteArray();
                    paramd.args[0] = jpeg_data;
                } catch (Exception ee) {
                    
                }
            }
        });
    }

    private void process_a_shot_YUV(XC_MethodHook.MethodHookParam param) {
        try {
            
        } catch (Exception eee) {
            
        }
        Class callback = param.args[1].getClass();
        XposedHelpers.findAndHookMethod(callback, "onPictureTaken", byte[].class, android.hardware.Camera.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                try {
                    Camera loaclcam = (Camera) paramd.args[1];
                    onemwidth = loaclcam.getParameters().getPreviewSize().width;
                    onemhight = loaclcam.getParameters().getPreviewSize().height;
                    
                    File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                    need_to_show_toast = !toast_control.exists();
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "发现拍照\n宽：" + onemwidth + "\n高：" + onemhight + "\n格式：YUV_420_888", Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
                    if (control_file.exists()) {
                        return;
                    }
                    input = getYUVByBitmap(getBMP(video_path + "1000.bmp"));
                    paramd.args[0] = input;
                } catch (Exception ee) {
                    
                }
            }
        });
    }

    private void process_callback(XC_MethodHook.MethodHookParam param) {
        Class preview_cb_class = param.args[0].getClass();
        int need_stop = 0;
        File control_file = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "disable.jpg");
        if (control_file.exists()) {
            need_stop = 1;
        }
        File file = new File(video_path + "virtual.mp4");
        File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
        need_to_show_toast = !toast_control.exists();
        if (!file.exists()) {
            if (toast_content != null && need_to_show_toast) {
                try {
                    Toast.makeText(toast_content, "不存在替换视频\n" + toast_content.getPackageName() + "当前路径：" + video_path, Toast.LENGTH_SHORT).show();
                } catch (Exception ee) {
                    
                }
            }
            need_stop = 1;
        }
        int finalNeed_stop = need_stop;
        XposedHelpers.findAndHookMethod(preview_cb_class, "onPreviewFrame", byte[].class, android.hardware.Camera.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                Camera localcam = (android.hardware.Camera) paramd.args[1];
                if (localcam.equals(camera_onPreviewFrame)) {
                    while (data_buffer == null) {
                    }
                    System.arraycopy(data_buffer, 0, paramd.args[0], 0, Math.min(data_buffer.length, ((byte[]) paramd.args[0]).length));
                } else {
                    camera_callback_calss = preview_cb_class;
                    camera_onPreviewFrame = (android.hardware.Camera) paramd.args[1];
                    mwidth = camera_onPreviewFrame.getParameters().getPreviewSize().width;
                    mhight = camera_onPreviewFrame.getParameters().getPreviewSize().height;
                    int frame_Rate = camera_onPreviewFrame.getParameters().getPreviewFrameRate();
                    
                    File toast_control = new File(Environment.getExternalStorageDirectory().getPath() + "/DCIM/Camera1/" + "no_toast.jpg");
                    need_to_show_toast = !toast_control.exists();
                    if (toast_content != null && need_to_show_toast) {
                        try {
                            Toast.makeText(toast_content, "发现预览\n宽：" + mwidth + "\n高：" + mhight + "\n" + "需要视频分辨率与其完全相同", Toast.LENGTH_SHORT).show();
                        } catch (Exception ee) {
                            
                        }
                    }
                    if (finalNeed_stop == 1) {
                        return;
                    }
                    if (hw_decode_obj != null) {
                        hw_decode_obj.stopDecode();
                    }
                    hw_decode_obj = new VideoToFrames();
                    hw_decode_obj.setSaveFrames("", OutputImageFormat.NV21);
                    hw_decode_obj.decode(video_path + "virtual.mp4");
                    while (data_buffer == null) {
                    }
                    System.arraycopy(data_buffer, 0, paramd.args[0], 0, Math.min(data_buffer.length, ((byte[]) paramd.args[0]).length));
                }

            }
        });

    }

    private void process_camera2Session_callback(CameraCaptureSession.StateCallback callback_calss){
        if (callback_calss == null){
            return;
        }
        XposedHelpers.findAndHookMethod(callback_calss.getClass(), "onConfigureFailed", CameraCaptureSession.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                
            }

        });

        XposedHelpers.findAndHookMethod(callback_calss.getClass(), "onConfigured", CameraCaptureSession.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                
            }
        });

        XposedHelpers.findAndHookMethod( callback_calss.getClass(), "onClosed", CameraCaptureSession.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                
            }
        });
    }



    //以下代码来源：https://blog.csdn.net/jacke121/article/details/73888732
    private Bitmap getBMP(String file) throws Throwable {
        return BitmapFactory.decodeFile(file);
    }

    private static byte[] rgb2YCbCr420(int[] pixels, int width, int height) {
        int len = width * height;
        // yuv格式数组大小，y亮度占len长度，u,v各占len/4长度。
        byte[] yuv = new byte[len * 3 / 2];
        int y, u, v;
        for (int i = 0; i < height; i++) {
            for (int j = 0; j < width; j++) {
                int rgb = (pixels[i * width + j]) & 0x00FFFFFF;
                int r = rgb & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = (rgb >> 16) & 0xFF;
                // 套用公式
                y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                y = y < 16 ? 16 : (Math.min(y, 255));
                u = u < 0 ? 0 : (Math.min(u, 255));
                v = v < 0 ? 0 : (Math.min(v, 255));
                // 赋值
                yuv[i * width + j] = (byte) y;
                yuv[len + (i >> 1) * width + (j & ~1)] = (byte) u;
                yuv[len + +(i >> 1) * width + (j & ~1) + 1] = (byte) v;
            }
        }
        return yuv;
    }

    private static byte[] getYUVByBitmap(Bitmap bitmap) {
        if (bitmap == null) {
            return null;
        }
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int size = width * height;
        int[] pixels = new int[size];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        return rgb2YCbCr420(pixels, width, height);
    }
}

