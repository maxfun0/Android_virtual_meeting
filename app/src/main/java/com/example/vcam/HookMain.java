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
    private static volatile Runnable previewScanNow = null;
    private static String lastPreviewDiagSig = "";
    private static int previewDiagCount = 0;
    public static Surface c2_virtual_surface;
    public static SurfaceTexture c2_virtual_surfaceTexture;
    public boolean need_recreate;
    public static CameraDevice.StateCallback c2_state_cb;
    public static CaptureRequest.Builder c2_builder;
    public static SessionConfiguration fake_sessionConfiguration;
    public static SessionConfiguration sessionConfiguration;
    public static OutputConfiguration outputConfiguration;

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
    private static final java.util.Set<Class<?>> hookedCameraDeviceClasses =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Class<?>>());
    private static final java.util.Set<Class<?>> hookedSessionCallbackClasses =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Class<?>>());
    private static final java.util.Set<Class<?>> hookedStateCallbackClasses =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Class<?>>());
    private static final java.util.Set<Class<?>> hookedPreviewCallbackClasses =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Class<?>>());
    private static final java.util.Set<Surface> knownImageReaderSurfaces =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Surface, Boolean>()));
    private static final Map<Object, Surface> imageReaderSurfaceMap =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Surface>());
    private static final Object CAMERA2_PLAY_LOCK = new Object();
    private static final Object VIRTUAL_SURFACE_LOCK = new Object();
    private static final Object SENSOR_WRAP_LOCK = new Object();
    private static final Map<android.hardware.SensorEventListener, android.hardware.SensorEventListener>
            sensorListenerWrappers = new java.util.IdentityHashMap<>();
    private static final Map<android.hardware.SensorEventListener, java.util.Set<android.hardware.Sensor>>
            sensorListenerSensors = new java.util.IdentityHashMap<>();
    private static volatile HookMain instanceRef = null;
    private static volatile CameraDevice activeCameraDevice = null;
    private static volatile long lastOpenCameraMs = 0L;
    private static volatile boolean videoSessionPrepared = false;
    private static volatile long currentSessionStartUs = 0L;
    public Context toast_content;

    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) throws Exception {
        instanceRef = this;
        // Mic injection: feed virtual.mp4 audio into AudioRecord.read()
        // Controlled via VcamConfig (OutProvider -> SharedPreferences), no .jpg flags.
        if (!BuildConfig.APPLICATION_ID.equals(lpparam.packageName)) {
            AudioInjector.loadNativeOnce(modulePath, lpparam.packageName);
            ScreenKeepAwake.installHooks(lpparam.classLoader);
            PlaybackOverlay.installHooks(lpparam.classLoader);
        }
        hookAudioRecord(lpparam.classLoader);

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "setPreviewTexture", SurfaceTexture.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                File file = new File(video_path + "virtual.mp4");
                if (file.exists()) {
                    if (VcamConfig.isDisabled()) {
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
                }
            }
        });

        XposedHelpers.findAndHookMethod("android.hardware.camera2.CameraManager", lpparam.classLoader, "openCamera", String.class, CameraDevice.StateCallback.class, Handler.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (param.args[1] == null) {
                    return;
                }
                lastOpenCameraMs = System.currentTimeMillis();
                c2_state_cb = (CameraDevice.StateCallback) param.args[1];
                c2_state_callback = param.args[1].getClass();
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
                    lastOpenCameraMs = System.currentTimeMillis();
                    c2_state_cb = (CameraDevice.StateCallback) param.args[2];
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
            }
        });

        XposedHelpers.findAndHookMethod("android.app.Instrumentation", lpparam.classLoader, "callApplicationOnCreate", Application.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                super.afterHookedMethod(param);
                if (param.args[0] instanceof Application) {
                    try {
                        toast_content = ((Application) param.args[0]).getApplicationContext();
                        VcamConfig.init(toast_content);
                        AudioInjector.initContext(toast_content);
                    } catch (Exception ee) {
                        
                    }
                    boolean force_private = false;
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
                        if (auth_statue < 1 || force_private) {
                            try {
                                File baseDir = toast_content.getExternalFilesDir(null);
                                if (baseDir == null) baseDir = toast_content.getFilesDir();
                                if (baseDir != null) {
                                    File shown_file = new File(baseDir, "Camera1");
                                    if ((!shown_file.isDirectory()) && shown_file.exists()) {
                                        shown_file.delete();
                                    }
                                    if (!shown_file.exists()) {
                                        shown_file.mkdirs();
                                    }
                                    video_path = shown_file.getAbsolutePath() + "/";
                                }
                            } catch (Throwable ignored) {}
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
                if (!file.exists()) {
                    return;
                }
                if (VcamConfig.isDisabled()) {
                    return;
                }
                is_someone_playing = false;
                videoSessionPrepared = false;
                final long c1StartUs = prepareVideoSessionStart();
                LocalSoundPlayer.onVideoStarted();
                AudioInjector.onVideoStarted();
                ScreenKeepAwake.onVideoStarted();
                PlaybackOverlay.onVideoStarted();
                start_preview_camera = (Camera) param.thisObject;
                if (ori_holder != null) {

                    if (ori_holder.getSurface() == null || !ori_holder.getSurface().isValid()) {
                        return;
                    }
                    if (mplayer1 != null) {
                        try { mplayer1.release(); } catch (Throwable ignored) {}
                    }
                    mplayer1 = new MediaPlayer();
                    mplayer1.setSurface(ori_holder.getSurface());
                    mplayer1.setVolume(0, 0);
                    mplayer1.setLooping(false);

                    mplayer1.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                        @Override
                        public void onPrepared(MediaPlayer mp) {
                            int ms = (int) (c1StartUs / 1000L);
                            if (ms > 100 && ms < mp.getDuration()) mp.seekTo(ms);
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

                    if (mMediaPlayer != null) {
                        try { mMediaPlayer.release(); } catch (Throwable ignored) {}
                    }
                    mMediaPlayer = new MediaPlayer();

                    mMediaPlayer.setSurface(mSurface);

                    mMediaPlayer.setVolume(0, 0);
                    mMediaPlayer.setLooping(false);

                    mMediaPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                        @Override
                        public void onPrepared(MediaPlayer mp) {
                            int ms = (int) (c1StartUs / 1000L);
                            if (ms > 100 && ms < mp.getDuration()) mp.seekTo(ms);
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

        XC_MethodHook c1StopHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object cam = param.thisObject;
                if (cam != null && (cam.equals(origin_preview_camera)
                        || cam.equals(start_preview_camera)
                        || cam.equals(camera_onPreviewFrame)
                        || cam.equals(mcamera1))) {
                    boolean isRelease = "release".equals(param.method.getName());
                    if (isRelease) {
                        if (cam.equals(origin_preview_camera)) origin_preview_camera = null;
                        if (cam.equals(start_preview_camera)) start_preview_camera = null;
                        if (cam.equals(camera_onPreviewFrame)) camera_onPreviewFrame = null;
                        if (cam.equals(mcamera1)) mcamera1 = null;
                    }
                    stopCamera1Players();
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "release", c1StopHook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "stopPreview", c1StopHook);
        } catch (Throwable ignored) {}

        XposedHelpers.findAndHookMethod("android.hardware.Camera", lpparam.classLoader, "setPreviewDisplay", SurfaceHolder.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                
                File file = new File(video_path + "virtual.mp4");
                if (!file.exists()) {
                    return;
                }
                if (VcamConfig.isDisabled()) {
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
                if (!file.exists()) {
                    return;
                }
                if (param.args[0].equals(c2_virtual_surface)) {
                    return;
                }
                if (VcamConfig.isDisabled()) {
                    return;
                }
                Surface targetSurf = (Surface) param.args[0];
                if (!targetSurf.isValid()) {
                    return;
                }
                Surface vs = create_virtual_surface();
                if (vs == null || !vs.isValid()) {
                    return;
                }
                String surfaceInfo = targetSurf.toString();
                synchronized (CAMERA2_PLAY_LOCK) {
                    if (knownImageReaderSurfaces.contains(targetSurf) || surfaceInfo.contains("Surface(name=null)")) {
                        if (c2_reader_Surfcae == null || !c2_reader_Surfcae.isValid()) {
                            c2_reader_Surfcae = targetSurf;
                        } else if ((!c2_reader_Surfcae.equals(targetSurf))
                                && (c2_reader_Surfcae_1 == null || !c2_reader_Surfcae_1.isValid())) {
                            c2_reader_Surfcae_1 = targetSurf;
                        }
                        synchronized (c2_reader_surfaces) {
                            if (!c2_reader_surfaces.contains(targetSurf)) {
                                c2_reader_surfaces.add(targetSurf);
                            }
                        }
                    } else {
                        if (c2_preview_Surfcae == null || !c2_preview_Surfcae.isValid()) {
                            c2_preview_Surfcae = targetSurf;
                        } else if ((!c2_preview_Surfcae.equals(targetSurf))
                                && (c2_preview_Surfcae_1 == null || !c2_preview_Surfcae_1.isValid())) {
                            c2_preview_Surfcae_1 = targetSurf;
                        }
                    }
                }
                param.args[0] = vs;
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
                if (!file.exists()) {
                    return;
                }
                if (VcamConfig.isDisabled()) {
                    return;
                }
                Surface rm_surf = (Surface) param.args[0];
                boolean allStopped = false;
                synchronized (CAMERA2_PLAY_LOCK) {
                    if (rm_surf.equals(c2_preview_Surfcae)) {
                        c2_preview_Surfcae = null;
                        preview0Playing = null;
                        if (previewRotator0 != null) { previewRotator0.stop(); previewRotator0 = null; }
                        if (c2_player != null) { try { c2_player.release(); } catch (Throwable ignored) {} c2_player = null; }
                    }
                    if (rm_surf.equals(c2_preview_Surfcae_1)) {
                        c2_preview_Surfcae_1 = null;
                        preview1Playing = null;
                        if (previewRotator1 != null) { previewRotator1.stop(); previewRotator1 = null; }
                        if (c2_player_1 != null) { try { c2_player_1.release(); } catch (Throwable ignored) {} c2_player_1 = null; }
                    }
                    if (rm_surf.equals(c2_reader_Surfcae_1)) {
                        c2_reader_Surfcae_1 = null;
                        reader1Decoding = null;
                        if (c2_hw_decode_obj_1 != null) { try { c2_hw_decode_obj_1.stopDecode(); } catch (Throwable ignored) {} c2_hw_decode_obj_1 = null; }
                    }
                    if (rm_surf.equals(c2_reader_Surfcae)) {
                        c2_reader_Surfcae = null;
                        reader0Decoding = null;
                        if (c2_hw_decode_obj != null) { try { c2_hw_decode_obj.stopDecode(); } catch (Throwable ignored) {} c2_hw_decode_obj = null; }
                    }
                    synchronized (c2_reader_surfaces) {
                        c2_reader_surfaces.remove(rm_surf);
                    }
                    VideoToFrames extraDec = readerDecoders.remove(rm_surf);
                    if (extraDec != null) {
                        try { extraDec.stopDecode(); } catch (Throwable ignored) {}
                    }
                    if (reader0Decoding == null && reader1Decoding == null
                            && preview0Playing == null && preview1Playing == null
                            && readerDecoders.isEmpty()) {
                        videoSessionPrepared = false;
                        allStopped = true;
                    }
                }
                if (allStopped) {
                    AudioInjector.onVideoStopped();
                    LocalSoundPlayer.onVideoStopped();
                    ScreenKeepAwake.onVideoStopped();
                    PlaybackOverlay.onVideoStopped();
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
                if (!file.exists()) {
                    return;
                }

                if (VcamConfig.isDisabled()) {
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
                        if (!(r instanceof Surface)) return;
                        Surface s = (Surface) r;
                        if (!s.isValid()) return;

                        // Filter out RGBA / RGB screen-capture / MediaProjection ImageReaders
                        int fmt = imageReaderFormat;
                        if (param.thisObject instanceof android.media.ImageReader) {
                            try {
                                fmt = ((android.media.ImageReader) param.thisObject).getImageFormat();
                            } catch (Throwable ignored) {}
                        }
                        if (!isCameraImageFormat(fmt)) {
                            return;
                        }
                        knownImageReaderSurfaces.add(s);
                        if (param.thisObject != null) {
                            imageReaderSurfaceMap.put(param.thisObject, s);
                        }

                        if (VcamConfig.isDisabled()) return;
                        if (!new File(video_path + "virtual.mp4").exists()) return;

                        // Only auto-start decoding from getSurface() when a Camera2 open/session is active
                        boolean cameraActiveNow = activeCameraDevice != null
                                || (System.currentTimeMillis() - lastOpenCameraMs) < 5000L;
                        if (!cameraActiveNow) {
                            return;
                        }

                        boolean isNew = false;
                        synchronized (CAMERA2_PLAY_LOCK) {
                            synchronized (c2_reader_surfaces) {
                                if (!c2_reader_surfaces.contains(s)) {
                                    c2_reader_surfaces.add(s);
                                    isNew = true;
                                }
                            }
                            if (c2_reader_Surfcae == null || !c2_reader_Surfcae.isValid()) {
                                c2_reader_Surfcae = s;
                                isNew = true;
                            } else if (!c2_reader_Surfcae.equals(s)
                                    && (c2_reader_Surfcae_1 == null || !c2_reader_Surfcae_1.isValid())) {
                                c2_reader_Surfcae_1 = s;
                                isNew = true;
                            }
                        }
                        if (isNew) {
                            try { process_camera2_play(); } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }

        try {
            XposedHelpers.findAndHookMethod("android.media.ImageReader", lpparam.classLoader, "close", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject == null) return;
                        Surface s = imageReaderSurfaceMap.remove(param.thisObject);
                        if (s == null) return;
                        boolean allStopped = false;
                        synchronized (CAMERA2_PLAY_LOCK) {
                            boolean touched = false;
                            if (s.equals(c2_reader_Surfcae)) {
                                c2_reader_Surfcae = null;
                                reader0Decoding = null;
                                if (c2_hw_decode_obj != null) {
                                    try { c2_hw_decode_obj.stopDecode(); } catch (Throwable ignored) {}
                                    c2_hw_decode_obj = null;
                                }
                                touched = true;
                            }
                            if (s.equals(c2_reader_Surfcae_1)) {
                                c2_reader_Surfcae_1 = null;
                                reader1Decoding = null;
                                if (c2_hw_decode_obj_1 != null) {
                                    try { c2_hw_decode_obj_1.stopDecode(); } catch (Throwable ignored) {}
                                    c2_hw_decode_obj_1 = null;
                                }
                                touched = true;
                            }
                            synchronized (c2_reader_surfaces) {
                                if (c2_reader_surfaces.remove(s)) touched = true;
                            }
                            VideoToFrames extraDec = readerDecoders.remove(s);
                            if (extraDec != null) {
                                try { extraDec.stopDecode(); } catch (Throwable ignored) {}
                                touched = true;
                            }
                            if (touched && !hasActiveVirtualVideo()) {
                                videoSessionPrepared = false;
                                allStopped = true;
                            }
                        }
                        if (allStopped) {
                            AudioInjector.onVideoStopped();
                            LocalSoundPlayer.onVideoStopped();
                            ScreenKeepAwake.onVideoStopped();
                            PlaybackOverlay.onVideoStopped();
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}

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
                if (!AudioInjector.isVideoSessionActive() || !AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                Object resObj = param.getResult();
                if (!(resObj instanceof Integer)) return;
                int ret = (Integer) resObj;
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
                if (!AudioInjector.isVideoSessionActive() || !AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                Object resObj = param.getResult();
                if (!(resObj instanceof Integer)) return;
                int ret = (Integer) resObj;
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
                if (!AudioInjector.isVideoSessionActive() || !AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                Object resObj = param.getResult();
                if (!(resObj instanceof Integer)) return;
                int ret = (Integer) resObj;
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
                if (!AudioInjector.isVideoSessionActive() || !AudioInjector.isMicInjectEnabled() || !AudioInjector.hasVideoWithAudio()) return;
                Object resObj = param.getResult();
                if (!(resObj instanceof Integer)) return;
                int ret = (Integer) resObj;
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
            // Wrap listeners at registration & map back at unregisterListener so
            // SensorOrientationController never leaks or receives callbacks after destroy.
            XC_MethodHook wrap = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length < 2) return;
                        final Object orig = param.args[0];
                        if (orig == null || orig instanceof android.hardware.SensorEventListener
                                && orig.getClass().getName().startsWith("com.example.vcam")) return;
                        if (!(orig instanceof android.hardware.SensorEventListener)) return;
                        if (!orig.getClass().getName().contains("SensorOrientationController")) return;
                        final android.hardware.SensorEventListener listener =
                                (android.hardware.SensorEventListener) orig;
                        final android.hardware.Sensor sensor = (param.args[1] instanceof android.hardware.Sensor)
                                ? (android.hardware.Sensor) param.args[1] : null;
                        android.hardware.SensorEventListener wrapped;
                        synchronized (SENSOR_WRAP_LOCK) {
                            wrapped = sensorListenerWrappers.get(listener);
                            if (wrapped == null) {
                                wrapped = new android.hardware.SensorEventListener() {
                                    @Override public void onSensorChanged(android.hardware.SensorEvent e) {
                                        boolean wantSensorLand = VcamConfig.isSensorLand();
                                        boolean wantPreviewRotate = VcamConfig.isPreviewRotate();
                                        if (!wantSensorLand && !wantPreviewRotate) {
                                            listener.onSensorChanged(e);
                                            return;
                                        }
                                        try {
                                            int type = e.sensor.getType();
                                            if ((type == android.hardware.Sensor.TYPE_ACCELEROMETER
                                                    || type == android.hardware.Sensor.TYPE_GRAVITY)
                                                    && e.values.length >= 3) {
                                                float ax = Math.abs(e.values[0]);
                                                float ay = Math.abs(e.values[1]);
                                                if (ay > 4f && ay > ax * 1.3f) {
                                                    deviceOrientation = 0;
                                                } else if (ax > 4f && ax > ay * 1.3f) {
                                                    deviceOrientation = e.values[0] >= 0 ? 1 : 2;
                                                }
                                                // Only spoof orientation while our camera is actually active
                                                // (or opening), so watching a shared screen never fakes landscape.
                                                boolean cameraLive = isCameraCurrentlyActive()
                                                        || (System.currentTimeMillis() - lastOpenCameraMs) < 3000L;
                                                if (wantSensorLand && cameraLive) {
                                                    e.values[0] = 9.81f;
                                                    e.values[1] = 0f;
                                                    e.values[2] = 0f;
                                                }
                                            }
                                        } catch (Throwable ignored) {}
                                        listener.onSensorChanged(e);
                                    }
                                    @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) {
                                        listener.onAccuracyChanged(s, a);
                                    }
                                };
                                sensorListenerWrappers.put(listener, wrapped);
                            }
                            if (sensor != null) {
                                java.util.Set<android.hardware.Sensor> sSet = sensorListenerSensors.get(listener);
                                if (sSet == null) {
                                    sSet = new java.util.HashSet<>();
                                    sensorListenerSensors.put(listener, sSet);
                                }
                                sSet.add(sensor);
                            }
                        }
                        param.args[0] = wrapped;
                    } catch (Throwable ignored) {}
                }
            };

            XC_MethodHook unwrapAll = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length == 0 || !(param.args[0] instanceof android.hardware.SensorEventListener)) {
                            return;
                        }
                        android.hardware.SensorEventListener orig = (android.hardware.SensorEventListener) param.args[0];
                        android.hardware.SensorEventListener wrapped;
                        synchronized (SENSOR_WRAP_LOCK) {
                            wrapped = sensorListenerWrappers.remove(orig);
                            sensorListenerSensors.remove(orig);
                        }
                        if (wrapped != null) {
                            param.args[0] = wrapped;
                        }
                    } catch (Throwable ignored) {}
                }
            };

            XC_MethodHook unwrapOne = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length < 2 || !(param.args[0] instanceof android.hardware.SensorEventListener)) {
                            return;
                        }
                        android.hardware.SensorEventListener orig = (android.hardware.SensorEventListener) param.args[0];
                        android.hardware.Sensor sensor = (param.args[1] instanceof android.hardware.Sensor)
                                ? (android.hardware.Sensor) param.args[1] : null;
                        android.hardware.SensorEventListener wrapped;
                        synchronized (SENSOR_WRAP_LOCK) {
                            wrapped = sensorListenerWrappers.get(orig);
                            if (wrapped != null && sensor != null) {
                                java.util.Set<android.hardware.Sensor> sSet = sensorListenerSensors.get(orig);
                                if (sSet != null) {
                                    sSet.remove(sensor);
                                    if (sSet.isEmpty()) {
                                        sensorListenerSensors.remove(orig);
                                        sensorListenerWrappers.remove(orig);
                                    }
                                }
                            }
                        }
                        if (wrapped != null) {
                            param.args[0] = wrapped;
                        }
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
            try {
                XposedHelpers.findAndHookMethod("android.hardware.SensorManager", cl,
                        "unregisterListener", android.hardware.SensorEventListener.class, unwrapAll);
            } catch (Throwable ignored) {}
            try {
                XposedHelpers.findAndHookMethod("android.hardware.SensorManager", cl,
                        "unregisterListener", android.hardware.SensorEventListener.class,
                        android.hardware.Sensor.class, unwrapOne);
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {
        }
    }



    static void triggerPreviewRotationCheck() {
        Runnable r = previewScanNow;
        if (r != null) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
        }
    }

    // Opt-in local preview counter-rotation (default OFF via KEY_PREVIEW_ROTATE).
    // Improvements in v4.55:
    // - Computes LCA (videoCountInSubtree) across visible video surfaces so each view's
    //   ancestor walk & subtree hint scan strictly stay inside its own exclusive branch
    //   (prevents meeting-level toolbars/banners containing "共享屏幕" from contaminating local preview).
    // - Skips toolbar/button widgets during subtree hint scan.
    // - Fixes v4.54 SKIP_EXCL bug: when shared screen is excluded and 1 unexcluded view remains,
    //   rotate that sole remaining view instead of leaving local preview sideways.
    // - Adds asymmetric 2-view PiP fallback (PIP_SMALL): when 2 unlabeled views exist and one is
    //   clearly a large stage (>=24% screen) while the other is a small corner PiP (<=20% and <=1/3
    //   of stage), rotate ONLY the small PiP without touching the large shared screen.
    // - Always checks direct LOCAL hints independently before broader share hints.
    private void hookPreviewViewRotation(ClassLoader cl) {
        try {
            final java.util.Set<android.view.View> rotatedViews =
                    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<android.view.View, Boolean>());
            final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable[] loopHolder = new Runnable[1];
            final Runnable applyOnce = () -> {
                boolean active = VcamConfig.isPreviewRotate() && isCameraCurrentlyActive();
                if (!active && rotatedViews.isEmpty()) return;
                try {
                    if (!active) {
                        restoreRotatedViews(rotatedViews, null);
                        return;
                    }
                    android.app.Activity a = previewScanActivity == null
                            ? null : previewScanActivity.get();
                    if (a == null || a.isFinishing() || a.isDestroyed()) return;
                    android.view.View root = a.getWindow().getDecorView();
                    if (root == null || root.getWidth() <= 0 || root.getHeight() <= 0) return;

                    java.util.List<android.view.View> allViews = new java.util.ArrayList<>();
                    collectPreviewViews(root, allViews);

                    // 1. Collect currently visible video surfaces & count how many live under each ancestor
                    java.util.List<android.view.View> visibleViews = new java.util.ArrayList<>();
                    java.util.List<long[]> visibleAreas = new java.util.ArrayList<>();
                    java.util.List<android.graphics.Rect> visibleRects = new java.util.ArrayList<>();
                    java.util.Map<android.view.View, Integer> videoCountInSubtree = new java.util.IdentityHashMap<>();
                    android.graphics.Rect vis = new android.graphics.Rect();
                    int rootArea = Math.max(1, root.getWidth() * root.getHeight());

                    for (android.view.View v : allViews) {
                        if (!v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) continue;
                        android.graphics.Rect r = new android.graphics.Rect();
                        if (!v.getGlobalVisibleRect(r)) continue;
                        int vw = r.width();
                        int vh = r.height();
                        if (vw < 80 || vh < 80) continue;
                        long area = (long) vw * vh;
                        visibleViews.add(v);
                        visibleAreas.add(new long[]{area});
                        visibleRects.add(r);

                        android.view.View cur = v;
                        while (cur != null) {
                            Integer cnt = videoCountInSubtree.get(cur);
                            videoCountInSubtree.put(cur, cnt == null ? 1 : (cnt + 1));
                            if (cur == root) break;
                            android.view.ViewParent p = cur.getParent();
                            cur = (p instanceof android.view.View) ? (android.view.View) p : null;
                        }
                    }

                    android.view.View bestLocal = null;
                    long bestLocalArea = 0;
                    android.view.View onlyUnknown = null;
                    long onlyUnknownArea = 0;
                    java.util.List<android.view.View> unknownViews = new java.util.ArrayList<>();
                    java.util.List<Long> unknownAreas = new java.util.ArrayList<>();
                    int excludedCount = 0;
                    StringBuilder diag = new StringBuilder();

                    for (int i = 0; i < visibleViews.size(); i++) {
                        android.view.View v = visibleViews.get(i);
                        long area = visibleAreas.get(i)[0];
                        android.graphics.Rect r = visibleRects.get(i);

                        // Check own/exclusive-branch metadata independently so toolbar text cannot poison LOCAL
                        String directLocal = findLocalPreviewReason(v, root, videoCountInSubtree);
                        String directShare = findShareDirectReason(v, root, videoCountInSubtree);
                        String branchShare = (directShare != null)
                                ? directShare
                                : (directLocal != null ? null : findShareSubtreeReason(v, root, videoCountInSubtree));

                        String tag;
                        if (directShare != null) {
                            tag = "EXCL(" + directShare + ")";
                            excludedCount++;
                        } else if (directLocal != null) {
                            tag = "LOCAL(" + directLocal + ")";
                            if (area > bestLocalArea) {
                                bestLocalArea = area;
                                bestLocal = v;
                            }
                        } else if (branchShare != null) {
                            tag = "EXCL(" + branchShare + ")";
                            excludedCount++;
                        } else {
                            tag = "UNK";
                            unknownViews.add(v);
                            unknownAreas.add(area);
                            if (unknownViews.size() == 1) {
                                onlyUnknown = v;
                                onlyUnknownArea = area;
                            } else {
                                onlyUnknown = null;
                            }
                        }

                        if (diag.length() < 950) {
                            diag.append("[").append(tag)
                                .append(" ").append(v.getClass().getSimpleName())
                                .append(" id=").append(safeResName(v))
                                .append(" ").append(v.getWidth()).append("x").append(v.getHeight())
                                .append(" pos=").append(r.left).append(",").append(r.top)
                                .append(" vis=").append(r.width()).append("x").append(r.height())
                                .append(" pct=").append((area * 100L) / rootArea).append("%")
                                .append(" p=").append(shortParentChain(v, 4))
                                .append("]");
                        }
                    }

                    // Selection priority:
                    // 1) Explicit LOCAL preview match (within exclusive branch below multi-view LCA).
                    // 2) Sole remaining UNK view (works BOTH when no share screen exists AND when the
                    //    shared screen was excluded as EXCL — fixes v4.54 SKIP_EXCL regression!).
                    // 3) Asymmetric 2-view screen-share layout (PIP_SMALL): when both views are unlabeled
                    //    with 1 large stage (>=24% screen) and 1 small PiP (<=20% screen and <=1/3 of stage),
                    //    pick ONLY the small PiP so the large shared screen stays upright.
                    android.view.View best = null;
                    long bestArea = 0;
                    String pickMode;
                    if (bestLocal != null) {
                        best = bestLocal;
                        bestArea = bestLocalArea;
                        pickMode = "LOCAL";
                    } else if (unknownViews.size() == 1 && onlyUnknown != null) {
                        best = onlyUnknown;
                        bestArea = onlyUnknownArea;
                        pickMode = excludedCount > 0 ? "REMAIN_UNK" : "SOLE_UNK";
                    } else if (excludedCount == 0 && unknownViews.size() == 2) {
                        long a0 = unknownAreas.get(0);
                        long a1 = unknownAreas.get(1);
                        long bigA = Math.max(a0, a1);
                        long smallA = Math.min(a0, a1);
                        boolean clearAsymmetry = bigA >= (rootArea * 24L) / 100L
                                && smallA <= (rootArea * 20L) / 100L
                                && smallA * 3L <= bigA;
                        if (clearAsymmetry) {
                            best = (a0 < a1) ? unknownViews.get(0) : unknownViews.get(1);
                            bestArea = smallA;
                            pickMode = "PIP_SMALL";
                        } else {
                            pickMode = "SKIP_MULTI";
                        }
                    } else if (excludedCount > 0 && unknownViews.isEmpty()) {
                        pickMode = "SKIP_EXCL";
                    } else if (unknownViews.size() > 1) {
                        pickMode = "SKIP_MULTI";
                    } else {
                        pickMode = "SKIP_NONE";
                    }

                    String sig = pickMode + "|" + deviceOrientation + "|" + diag.toString();
                    if (diag.length() > 0 && !sig.equals(lastPreviewDiagSig) && previewDiagCount < 40) {
                        lastPreviewDiagSig = sig;
                        previewDiagCount++;
                        try {
                            XposedBridge.log("[VCAM][preview] orient=" + deviceOrientation
                                    + " picked=" + (best != null ? safeResName(best) + "/" + best.getClass().getSimpleName() : "none")
                                    + " mode=" + pickMode
                                    + " views=" + diag.toString());
                        } catch (Throwable ignored) {}
                    }

                    restoreRotatedViews(rotatedViews, best);
                    if (best == null) return;
                    float wantRotation = deviceOrientation == 0 ? -90f
                            : deviceOrientation == 2 ? 180f : 0f;
                    // Only scale up full-screen local preview (>=40% area); keep corner PiP at 1.0x
                    float wantScale = (deviceOrientation == 0 && bestArea >= (rootArea * 40L) / 100L) ? 1.7f : 1f;
                    if (best.getRotation() != wantRotation
                            || best.getScaleX() != wantScale
                            || best.getScaleY() != wantScale
                            || best.getPivotX() != best.getWidth() / 2f
                            || best.getPivotY() != best.getHeight() / 2f) {
                        best.setPivotX(best.getWidth() / 2f);
                        best.setPivotY(best.getHeight() / 2f);
                        best.setRotation(wantRotation);
                        best.setScaleX(wantScale);
                        best.setScaleY(wantScale);
                    }
                    if (wantRotation != 0f || wantScale != 1f) {
                        rotatedViews.add(best);
                    } else {
                        rotatedViews.remove(best);
                    }
                } catch (Throwable ignored) {}
            };
            previewScanNow = applyOnce;

            XC_MethodHook scan = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    previewScanActivity = new java.lang.ref.WeakReference<>(
                            (android.app.Activity) param.thisObject);
                    if (previewScanRunning) return;
                    previewScanRunning = true;
                    loopHolder[0] = () -> {
                        h.postDelayed(loopHolder[0], 1000);
                        applyOnce.run();
                    };
                    h.postDelayed(loopHolder[0], 500);
                }
            };
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onResume", scan);
        } catch (Throwable ignored) {}
    }

    private void restoreRotatedViews(java.util.Set<android.view.View> rotatedViews, android.view.View keep) {
        java.util.Iterator<android.view.View> it = rotatedViews.iterator();
        while (it.hasNext()) {
            android.view.View v = it.next();
            if (v == null) {
                it.remove();
                continue;
            }
            if (v == keep) continue;
            try {
                if (v.getRotation() != 0f || v.getScaleX() != 1f || v.getScaleY() != 1f) {
                    v.setRotation(0f);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                }
            } catch (Throwable ignored) {}
            it.remove();
        }
    }

    private static String normalizeTokens(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return raw.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                  .replaceAll("[^a-zA-Z0-9\\u4e00-\\u9fa5]+", " ")
                  .toLowerCase(java.util.Locale.US);
    }

    private static String findWordToken(String spacedLower, String[] tokens) {
        if (spacedLower.isEmpty()) return null;
        String padded = " " + spacedLower + " ";
        for (String t : tokens) {
            if (padded.contains(" " + t + " ")) return t;
        }
        return null;
    }

    private static boolean isPageBoundary(android.view.View v, android.view.View decorRoot) {
        if (v == null || v == decorRoot || v.getId() == android.R.id.content) return true;
        String cls = v.getClass().getName().toLowerCase(java.util.Locale.US);
        return cls.contains("viewpager") || cls.contains("recyclerview")
                || cls.contains("decorview") || cls.contains("horizontalscrollview");
    }

    private static boolean isMultiVideoAncestor(android.view.View v,
                                                java.util.Map<android.view.View, Integer> videoCountInSubtree) {
        Integer c = videoCountInSubtree.get(v);
        return c != null && c >= 2;
    }

    private String matchShareKeyword(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String norm = normalizeTokens(raw);
        String compact = norm.replace(" ", "");
        String[] cnKeys = {
                "屏幕共享", "共享屏幕", "正在观看", "共享中", "停止共享", "文档共享",
                "白板", "批注", "激光笔", "发起共享", "共享", "分享", "缩放", "演示", "远端"
        };
        for (String k : cnKeys) {
            if (raw.contains(k)) return k;
        }
        String[] compactKeys = {
                "screenshare", "sharescreen", "sharescreencontainer", "screenshareview",
                "sharestage", "sharedoc", "docshare", "docview", "pptview", "pdfview",
                "whiteboard", "watchshare", "remotevideo", "remoteview", "remoterender",
                "remotesurface", "shareview", "sharecontainer", "sharecontent",
                "sharerender", "sharelayout", "photoview", "subsampling", "txremote", "txshare"
        };
        for (String k : compactKeys) {
            if (compact.contains(k)) return k;
        }
        String[] wordKeys = {
                "share", "shared", "sharing", "remote", "ppt", "pdf",
                "slide", "slides", "annot", "annotation", "doodle",
                "laser", "presenter", "board", "zoom", "zoomable"
        };
        return findWordToken(norm, wordKeys);
    }

    private String matchLocalKeyword(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String norm = normalizeTokens(raw);
        String compact = norm.replace(" ", "");
        String[] cnKeys = {"本地", "预览", "摄像头", "镜像", "我的视频", "自己"};
        for (String k : cnKeys) {
            if (raw.contains(k)) return k;
        }
        String[] compactKeys = {
                "localvideo", "localpreview", "localrender", "myvideo", "txlocal",
                "camerapreview", "selfview", "selfvideo", "selfpreview", "selfrender",
                "ownvideo", "camview", "myself"
        };
        for (String k : compactKeys) {
            if (compact.contains(k)) return k;
        }
        String[] wordKeys = {"local", "self", "preview", "camera", "capture", "mirror"};
        return findWordToken(norm, wordKeys);
    }

    private String inspectViewSelfMetadata(android.view.View v, boolean shareMode) {
        Class<?> c = v.getClass();
        for (int i = 0; c != null && i < 3; i++) {
            String name = c.getName();
            if (name.startsWith("android.") || name.startsWith("java.")) break;
            String m = shareMode ? matchShareKeyword(name) : matchLocalKeyword(name);
            if (m != null) return m;
            c = c.getSuperclass();
        }
        CharSequence desc = v.getContentDescription();
        if (desc != null) {
            String m = shareMode ? matchShareKeyword(desc.toString()) : matchLocalKeyword(desc.toString());
            if (m != null) return m;
        }
        Object tag = v.getTag();
        if (tag instanceof CharSequence) {
            String m = shareMode ? matchShareKeyword(tag.toString()) : matchLocalKeyword(tag.toString());
            if (m != null) return m;
        }
        String idName = safeResName(v);
        if (!idName.isEmpty()) {
            String m = shareMode ? matchShareKeyword(idName) : matchLocalKeyword(idName);
            if (m != null) return m;
        }
        return null;
    }

    private android.view.View findExclusiveBranchRoot(android.view.View view, android.view.View decorRoot,
                                                      java.util.Map<android.view.View, Integer> videoCountInSubtree) {
        android.view.View cur = view;
        android.view.View branchRoot = view;
        for (int depth = 0; cur != null && depth < 8; depth++) {
            if (isPageBoundary(cur, decorRoot)) break;
            if (cur != view && isMultiVideoAncestor(cur, videoCountInSubtree)) break;
            branchRoot = cur;
            android.view.ViewParent p = cur.getParent();
            cur = (p instanceof android.view.View) ? (android.view.View) p : null;
        }
        return branchRoot;
    }

    private String findShareDirectReason(android.view.View view, android.view.View decorRoot,
                                         java.util.Map<android.view.View, Integer> videoCountInSubtree) {
        android.view.View cur = view;
        for (int depth = 0; cur != null && depth < 6; depth++) {
            try {
                if (isPageBoundary(cur, decorRoot)) break;
                if (cur != view && isMultiVideoAncestor(cur, videoCountInSubtree)) break;
                String m = inspectViewSelfMetadata(cur, true);
                if (m != null) return m;
            } catch (Throwable ignored) {}
            android.view.ViewParent p = cur.getParent();
            cur = (p instanceof android.view.View) ? (android.view.View) p : null;
        }
        return null;
    }

    private String findShareSubtreeReason(android.view.View view, android.view.View decorRoot,
                                          java.util.Map<android.view.View, Integer> videoCountInSubtree) {
        android.view.View branchRoot = findExclusiveBranchRoot(view, decorRoot, videoCountInSubtree);
        if (branchRoot instanceof android.view.ViewGroup && branchRoot != view) {
            int[] budget = new int[]{80};
            return scanSubtreeForShareHints(branchRoot, budget);
        }
        return null;
    }

    private static boolean isControlChromeView(android.view.View v, String resName) {
        if (v instanceof android.widget.Button
                || v instanceof android.widget.ImageButton
                || v instanceof android.widget.CompoundButton) {
            return true;
        }
        if (resName != null && !resName.isEmpty()) {
            String low = resName.toLowerCase(java.util.Locale.US);
            String[] chromeKeys = {"btn", "button", "toolbar", "bottom", "menu", "tab", "nav", "action"};
            for (String k : chromeKeys) {
                if (low.contains(k)) return true;
            }
        }
        return false;
    }

    private String scanSubtreeForShareHints(android.view.View v, int[] budget) {
        if (v == null || budget[0] <= 0) return null;
        budget[0]--;
        try {
            String res = safeResName(v);
            if (!isControlChromeView(v, res)) {
                if (v instanceof android.widget.TextView) {
                    CharSequence t = ((android.widget.TextView) v).getText();
                    if (t != null && t.length() > 0 && t.length() <= 32) {
                        String s = t.toString();
                        String[] strictCn = {"正在观看", "共享中", "停止共享", "文档共享", "批注", "白板", "激光笔"};
                        for (String k : strictCn) {
                            if (s.contains(k)) return "txt:" + k;
                        }
                        String sLow = s.toLowerCase(java.util.Locale.US);
                        String[] strictEn = {"screen share", "screen sharing", "stop sharing", "shared screen", "watching"};
                        for (String k : strictEn) {
                            if (sLow.contains(k)) return "txt:" + k;
                        }
                    }
                }
                CharSequence desc = v.getContentDescription();
                if (desc != null && desc.length() > 0 && desc.length() <= 32) {
                    String m = matchShareKeyword(desc.toString());
                    if (m != null) return "desc:" + m;
                }
                if (!res.isEmpty()) {
                    String m = matchShareKeyword(res);
                    if (m != null) return "id:" + m;
                }
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount() && budget[0] > 0; i++) {
                    String hit = scanSubtreeForShareHints(g.getChildAt(i), budget);
                    if (hit != null) return hit;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private String findLocalPreviewReason(android.view.View view, android.view.View decorRoot,
                                          java.util.Map<android.view.View, Integer> videoCountInSubtree) {
        android.view.View cur = view;
        for (int depth = 0; cur != null && depth < 6; depth++) {
            try {
                if (isPageBoundary(cur, decorRoot)) break;
                if (cur != view && isMultiVideoAncestor(cur, videoCountInSubtree)) break;
                String m = inspectViewSelfMetadata(cur, false);
                if (m != null) return m;
            } catch (Throwable ignored) {}
            android.view.ViewParent p = cur.getParent();
            cur = (p instanceof android.view.View) ? (android.view.View) p : null;
        }
        return null;
    }

    private String safeResName(android.view.View v) {
        try {
            int id = v.getId();
            if (id != android.view.View.NO_ID && id != 0 && v.getResources() != null) {
                return v.getResources().getResourceEntryName(id);
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private String shortParentChain(android.view.View v, int maxDepth) {
        StringBuilder sb = new StringBuilder();
        android.view.ViewParent p = v.getParent();
        for (int i = 0; i < maxDepth && p instanceof android.view.View; i++) {
            android.view.View pv = (android.view.View) p;
            if (i > 0) sb.append(">");
            sb.append(pv.getClass().getSimpleName());
            String r = safeResName(pv);
            if (!r.isEmpty()) sb.append("#").append(r);
            p = pv.getParent();
        }
        return sb.toString();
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
                // Remove any legacy marker files left in target private dir by older builds
                try {
                    File privDir = new File(toast_content.getFilesDir(), "Camera1");
                    File[] files = privDir.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.getName().endsWith(".jpg")) f.delete();
                        }
                    }
                } catch (Throwable ignored) {}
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
            if ("virtual.mp4".equals(name)) {
                MediaSyncClock.resetSavedProgress();
            }
            
            
        } catch (Throwable th) {
            
        }
    }


    private static boolean isCameraImageFormat(int fmt) {
        // Reject RGBA/RGB formats typically used by MediaProjection screen sharing & screenshots
        return fmt == 0
                || fmt == android.graphics.ImageFormat.YUV_420_888
                || fmt == android.graphics.ImageFormat.NV21
                || fmt == android.graphics.ImageFormat.YV12
                || fmt == android.graphics.ImageFormat.JPEG
                || fmt == android.graphics.ImageFormat.PRIVATE;
    }

    static boolean isModuleDisabled() {
        return VcamConfig.isDisabled();
    }

    /**
     * Computes & applies the start position for a newly opened virtual video session:
     * - If "继续上次进度播放" is ON: resumes from MediaSyncClock.getResumeStartUs()
     * - If OFF ("从头播放"): resets video, mic audio, and local speaker audio cleanly to 00:00
     */
    static boolean hasActiveVirtualVideo() {
        return reader0Decoding != null || reader1Decoding != null
                || preview0Playing != null || preview1Playing != null
                || !readerDecoders.isEmpty();
    }

    static boolean isCameraCurrentlyActive() {
        return hasActiveVirtualVideo()
                || activeCameraDevice != null
                || camera_onPreviewFrame != null
                || start_preview_camera != null;
    }

    static boolean hasValidReaderSurface() {
        try {
            if (c2_reader_Surfcae != null && c2_reader_Surfcae.isValid()) return true;
            if (c2_reader_Surfcae_1 != null && c2_reader_Surfcae_1.isValid()) return true;
            synchronized (c2_reader_surfaces) {
                for (Surface s : c2_reader_surfaces) {
                    if (s != null && s.isValid()) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    static void onModuleTemporarilyDisabled(boolean keepOverlayForRestore) {
        stopAllPlayersStatic(keepOverlayForRestore);
    }

    static void onModuleReenabledFromOverlay() {
        HookMain inst = instanceRef;
        if (inst != null && !isModuleDisabled()) {
            try {
                if (hasValidReaderSurface()
                        || (c2_preview_Surfcae != null && c2_preview_Surfcae.isValid())) {
                    MediaSyncClock.markBackgroundInterrupted();
                    inst.process_camera2_play();
                }
            } catch (Throwable ignored) {}
        }
    }

    static void onVideoDecoderExited(VideoToFrames exited) {
        if (exited == null) return;
        boolean shouldStopAll = false;
        synchronized (CAMERA2_PLAY_LOCK) {
            boolean changed = false;
            if (exited == c2_hw_decode_obj) {
                c2_hw_decode_obj = null;
                reader0Decoding = null;
                changed = true;
            }
            if (exited == c2_hw_decode_obj_1) {
                c2_hw_decode_obj_1 = null;
                reader1Decoding = null;
                changed = true;
            }
            synchronized (readerDecoders) {
                java.util.Iterator<Map.Entry<Surface, VideoToFrames>> it = readerDecoders.entrySet().iterator();
                while (it.hasNext()) {
                    if (it.next().getValue() == exited) {
                        it.remove();
                        changed = true;
                    }
                }
            }
            if (changed && !hasActiveVirtualVideo()) {
                videoSessionPrepared = false;
                shouldStopAll = true;
            }
        }
        if (shouldStopAll) {
            AudioInjector.onVideoStopped();
            LocalSoundPlayer.onVideoStopped();
            ScreenKeepAwake.onVideoStopped();
            PlaybackOverlay.onVideoStopped();
        }
    }

    private long prepareVideoSessionStart() {
        if (videoSessionPrepared) {
            return currentSessionStartUs;
        }
        videoSessionPrepared = true;
        VcamConfig.forceRefresh();
        boolean autoResumeAfterInterrupt = MediaSyncClock.consumeBackgroundInterrupted();
        if (VcamConfig.isResumeProgress() || autoResumeAfterInterrupt) {
            boolean wasCompleted = MediaSyncClock.isPlaybackCompleted();
            long resumeUs = wasCompleted ? 0L : MediaSyncClock.getResumeStartUs();
            currentSessionStartUs = resumeUs;
            MediaSyncClock.anchorPosition(resumeUs);
            if (wasCompleted || autoResumeAfterInterrupt) {
                AudioInjector.seekToUs(resumeUs);
                LocalSoundPlayer.seekToUs(resumeUs);
            }
            return resumeUs;
        } else {
            currentSessionStartUs = 0L;
            MediaSyncClock.resetToStart();
            AudioInjector.seekToUs(0L);
            LocalSoundPlayer.seekToUs(0L);
            return 0L;
        }
    }

    private static void stopCamera1Players() {
        MediaSyncClock.saveCurrentProgressNow();
        videoSessionPrepared = false;
        currentSessionStartUs = 0L;
        try { if (hw_decode_obj != null) { hw_decode_obj.stopDecode(); hw_decode_obj = null; } } catch (Throwable ignored) {}
        try { if (mplayer1 != null) { mplayer1.release(); mplayer1 = null; } } catch (Throwable ignored) {}
        try { if (mMediaPlayer != null) { mMediaPlayer.release(); mMediaPlayer = null; } } catch (Throwable ignored) {}
        is_someone_playing = false;
        AudioInjector.onVideoStopped();
        LocalSoundPlayer.onVideoStopped();
        ScreenKeepAwake.onVideoStopped();
        PlaybackOverlay.onVideoStopped();
    }

    private void stopAllPlayers() {
        stopAllPlayersStatic(false);
    }

    static void stopAllPlayersStatic(boolean keepOverlayForRestore) {
        MediaSyncClock.saveCurrentProgressNow();
        synchronized (CAMERA2_PLAY_LOCK) {
            videoSessionPrepared = false;
            currentSessionStartUs = 0L;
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
            if (previewRotator0 != null) { try { previewRotator0.stop(); } catch (Throwable ignored) {} previewRotator0 = null; }
            if (previewRotator1 != null) { try { previewRotator1.stop(); } catch (Throwable ignored) {} previewRotator1 = null; }
        }
        AudioInjector.onVideoStopped();
        LocalSoundPlayer.onVideoStopped();
        ScreenKeepAwake.onVideoStopped();
        if (!keepOverlayForRestore) {
            PlaybackOverlay.onVideoStopped();
        }
    }


    // Local preview only: sensor spoof makes Tencent rotate its
    // preview sideways while the sent stream is correct. Counter-
    // rotate preview frames with a decoder; reader (sent) surfaces
    // are untouched. Returns true if decoder preview started.
    private boolean startPreviewDecoder(Surface surf, boolean first) {
        try {
            if (!VcamConfig.isSensorLand() || surf == null) return false;
            if (first && previewRotator0 != null) { previewRotator0.stop(); previewRotator0 = null; }
            if (!first && previewRotator1 != null) { previewRotator1.stop(); previewRotator1 = null; }
            PreviewRotator r = new PreviewRotator(surf,
                    video_path + "virtual.mp4", true);
            r.start();
            if (first) previewRotator0 = r; else previewRotator1 = r;
            return true;
        } catch (Throwable th) {
            return false;
        }
    }

    private void process_camera2_play() {
        if (isModuleDisabled()) {
            if (hasActiveVirtualVideo()) stopAllPlayers();
            return;
        }
        boolean shouldNotifyStarted = false;
        synchronized (CAMERA2_PLAY_LOCK) {
            if (isModuleDisabled()) return;

            boolean reader0Done = c2_reader_Surfcae == null || !c2_reader_Surfcae.isValid()
                    || c2_reader_Surfcae.equals(reader0Decoding);
            boolean reader1Done = c2_reader_Surfcae_1 == null || !c2_reader_Surfcae_1.isValid()
                    || c2_reader_Surfcae_1.equals(reader1Decoding);
            boolean preview0Done = c2_preview_Surfcae == null || !c2_preview_Surfcae.isValid()
                    || c2_preview_Surfcae.equals(preview0Playing);
            boolean preview1Done = c2_preview_Surfcae_1 == null || !c2_preview_Surfcae_1.isValid()
                    || c2_preview_Surfcae_1.equals(preview1Playing);
            boolean extraDone = true;
            synchronized (c2_reader_surfaces) {
                for (Surface s : c2_reader_surfaces) {
                    if (s == null || !s.isValid()) continue;
                    if (s.equals(c2_reader_Surfcae) || s.equals(c2_reader_Surfcae_1)) continue;
                    if (!readerDecoders.containsKey(s)) { extraDone = false; break; }
                }
            }
            if (reader0Done && reader1Done && preview0Done && preview1Done && extraDone
                    && hasActiveVirtualVideo()) {
                if (!AudioInjector.isVideoSessionActive()) {
                    AudioInjector.onVideoStarted();
                }
                PlaybackOverlay.ensureVisibleIfActive();
                return;
            }

            try {
                if (toast_content != null) {
                    File internal = new File(toast_content.getFilesDir(), "Camera1/virtual.mp4");
                    if (internal.exists() && internal.length() > 0) {
                        video_path = internal.getParentFile().getAbsolutePath() + "/";
                    }
                }
            } catch (Throwable ignored) {}

            if (!new File(video_path + "virtual.mp4").exists()) {
                return;
            }

            if (!hasActiveVirtualVideo()) {
                videoSessionPrepared = false;
            }
            long startUs = prepareVideoSessionStart();
            boolean newDecoderStarted = false;

            if (c2_reader_Surfcae != null && c2_reader_Surfcae.isValid()
                    && !c2_reader_Surfcae.equals(reader0Decoding)) {
                if (c2_hw_decode_obj != null) {
                    try { c2_hw_decode_obj.stopDecode(); } catch (Throwable ignored) {}
                    c2_hw_decode_obj = null;
                }
                VideoToFrames dec = new VideoToFrames();
                try {
                    dec.setSaveFrames("null", imageReaderFormat == 256
                            ? OutputImageFormat.JPEG : OutputImageFormat.NV21);
                    dec.set_surfcae(c2_reader_Surfcae);
                    dec.setStartPositionUs(startUs);
                    dec.decode(video_path + "virtual.mp4");
                    c2_hw_decode_obj = dec;
                    reader0Decoding = c2_reader_Surfcae;
                    newDecoderStarted = true;
                } catch (Throwable ignored) {}
            }

            if (c2_reader_Surfcae_1 != null && c2_reader_Surfcae_1.isValid()
                    && !c2_reader_Surfcae_1.equals(reader1Decoding)) {
                if (c2_hw_decode_obj_1 != null) {
                    try { c2_hw_decode_obj_1.stopDecode(); } catch (Throwable ignored) {}
                    c2_hw_decode_obj_1 = null;
                }
                VideoToFrames dec1 = new VideoToFrames();
                try {
                    dec1.setSaveFrames("null", imageReaderFormat == 256
                            ? OutputImageFormat.JPEG : OutputImageFormat.NV21);
                    dec1.set_surfcae(c2_reader_Surfcae_1);
                    dec1.setStartPositionUs(startUs);
                    dec1.decode(video_path + "virtual.mp4");
                    c2_hw_decode_obj_1 = dec1;
                    reader1Decoding = c2_reader_Surfcae_1;
                    newDecoderStarted = true;
                } catch (Throwable ignored) {}
            }

            if (c2_preview_Surfcae != null && c2_preview_Surfcae.isValid()
                    && !c2_preview_Surfcae.equals(preview0Playing)) {
                if (c2_player != null) {
                    try { c2_player.release(); } catch (Throwable ignored) {}
                    c2_player = null;
                }
                preview0Playing = c2_preview_Surfcae;
                boolean previewDec0 = startPreviewDecoder(c2_preview_Surfcae, true);
                if (!previewDec0) {
                    final MediaPlayer mp0 = new MediaPlayer();
                    c2_player = mp0;
                    try {
                        mp0.setSurface(c2_preview_Surfcae);
                        mp0.setVolume(0, 0);
                        mp0.setLooping(false);
                        mp0.setOnErrorListener((m, w, e) -> true);
                        mp0.setOnPreparedListener(mp -> {
                            try {
                                if (c2_player != mp) return;
                                long syncMs = MediaSyncClock.getCurrentPositionUs() / 1000L;
                                int dur = mp.getDuration();
                                if (dur > 0 && syncMs > 100 && syncMs < dur) {
                                    mp.seekTo((int) syncMs);
                                }
                                mp.start();
                            } catch (Throwable ignored) {}
                        });
                        mp0.setDataSource(video_path + "virtual.mp4");
                        mp0.prepareAsync();
                        newDecoderStarted = true;
                    } catch (Throwable ignored) {
                        try { mp0.release(); } catch (Throwable ignored2) {}
                        if (c2_player == mp0) c2_player = null;
                    }
                } else {
                    newDecoderStarted = true;
                }
            }

            if (c2_preview_Surfcae_1 != null && c2_preview_Surfcae_1.isValid()
                    && !c2_preview_Surfcae_1.equals(preview1Playing)) {
                if (c2_player_1 != null) {
                    try { c2_player_1.release(); } catch (Throwable ignored) {}
                    c2_player_1 = null;
                }
                preview1Playing = c2_preview_Surfcae_1;
                boolean previewDec1 = startPreviewDecoder(c2_preview_Surfcae_1, false);
                if (!previewDec1) {
                    final MediaPlayer mp1 = new MediaPlayer();
                    c2_player_1 = mp1;
                    try {
                        mp1.setSurface(c2_preview_Surfcae_1);
                        mp1.setVolume(0, 0);
                        mp1.setLooping(false);
                        mp1.setOnErrorListener((m, w, e) -> true);
                        mp1.setOnPreparedListener(mp -> {
                            try {
                                if (c2_player_1 != mp) return;
                                long syncMs = MediaSyncClock.getCurrentPositionUs() / 1000L;
                                int dur = mp.getDuration();
                                if (dur > 0 && syncMs > 100 && syncMs < dur) {
                                    mp.seekTo((int) syncMs);
                                }
                                mp.start();
                            } catch (Throwable ignored) {}
                        });
                        mp1.setDataSource(video_path + "virtual.mp4");
                        mp1.prepareAsync();
                        newDecoderStarted = true;
                    } catch (Throwable ignored) {
                        try { mp1.release(); } catch (Throwable ignored2) {}
                        if (c2_player_1 == mp1) c2_player_1 = null;
                    }
                } else {
                    newDecoderStarted = true;
                }
            }

            synchronized (c2_reader_surfaces) {
                java.util.Iterator<Surface> sit = c2_reader_surfaces.iterator();
                while (sit.hasNext()) {
                    Surface s = sit.next();
                    if (s == null || !s.isValid()) {
                        sit.remove();
                        continue;
                    }
                    if (s.equals(c2_reader_Surfcae) || s.equals(c2_reader_Surfcae_1)) continue;
                    if (readerDecoders.containsKey(s)) continue;
                    try {
                        VideoToFrames v = new VideoToFrames();
                        v.setSaveFrames("null", imageReaderFormat == 256
                                ? OutputImageFormat.JPEG : OutputImageFormat.NV21);
                        v.set_surfcae(s);
                        v.setStartPositionUs(startUs);
                        v.decode(video_path + "virtual.mp4");
                        readerDecoders.put(s, v);
                        newDecoderStarted = true;
                    } catch (Throwable ignored) {}
                }
            }

            shouldNotifyStarted = newDecoderStarted || hasActiveVirtualVideo();
        }
        if (shouldNotifyStarted) {
            AudioInjector.onVideoStarted();
            LocalSoundPlayer.onVideoStarted();
            ScreenKeepAwake.onVideoStarted();
            PlaybackOverlay.onVideoStarted();
        }
    }

    private Surface create_virtual_surface() {
        synchronized (VIRTUAL_SURFACE_LOCK) {
            if (need_recreate || c2_virtual_surface == null || !c2_virtual_surface.isValid()) {
                if (c2_virtual_surface != null) {
                    try { c2_virtual_surface.release(); } catch (Throwable ignored) {}
                    c2_virtual_surface = null;
                }
                if (c2_virtual_surfaceTexture != null) {
                    try { c2_virtual_surfaceTexture.release(); } catch (Throwable ignored) {}
                    c2_virtual_surfaceTexture = null;
                }
                c2_virtual_surfaceTexture = new SurfaceTexture(15);
                c2_virtual_surface = new Surface(c2_virtual_surfaceTexture);
                need_recreate = false;
            }
            return c2_virtual_surface;
        }
    }

    private void process_camera2_init(Class hooked_class) {
        if (hooked_class == null || !hookedStateCallbackClasses.add(hooked_class)) {
            return;
        }

        XposedHelpers.findAndHookMethod(hooked_class, "onOpened", CameraDevice.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (param.args[0] == null) return;
                Class<?> devCls = param.args[0].getClass();
                installCameraDeviceHooksOnce(devCls);

                if (isModuleDisabled()) {
                    return;
                }
                File file = new File(video_path + "virtual.mp4");
                if (!file.exists()) {
                    return;
                }
                MediaSyncClock.saveCurrentProgressNow();
                synchronized (CAMERA2_PLAY_LOCK) {
                    videoSessionPrepared = false;
                    activeCameraDevice = (CameraDevice) param.args[0];
                    need_recreate = true;
                    create_virtual_surface();
                    if (c2_player != null) {
                        try { c2_player.release(); } catch (Throwable ignored) {}
                        c2_player = null;
                    }
                    if (c2_hw_decode_obj_1 != null) {
                        try { c2_hw_decode_obj_1.stopDecode(); } catch (Throwable ignored) {}
                        c2_hw_decode_obj_1 = null;
                    }
                    if (c2_hw_decode_obj != null) {
                        try { c2_hw_decode_obj.stopDecode(); } catch (Throwable ignored) {}
                        c2_hw_decode_obj = null;
                    }
                    if (c2_player_1 != null) {
                        try { c2_player_1.release(); } catch (Throwable ignored) {}
                        c2_player_1 = null;
                    }
                    if (previewRotator0 != null) {
                        try { previewRotator0.stop(); } catch (Throwable ignored) {}
                        previewRotator0 = null;
                    }
                    if (previewRotator1 != null) {
                        try { previewRotator1.stop(); } catch (Throwable ignored) {}
                        previewRotator1 = null;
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
                }
                

            }
        });

        XposedHelpers.findAndHookMethod(hooked_class, "onError", CameraDevice.class, int.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                // Only swallow hardware errors caused by backgrounding or screen lock;
                // let real foreground camera errors propagate so target app state stays consistent.
                boolean bgOrLocked = ScreenKeepAwake.isBackgroundOrLocked(toast_content);
                if (bgOrLocked && !isModuleDisabled() && (hasActiveVirtualVideo() || hasValidReaderSurface())) {
                    MediaSyncClock.markBackgroundInterrupted();
                    param.setResult(null);
                } else if (param.args[0] != null && param.args[0] == activeCameraDevice) {
                    activeCameraDevice = null;
                    stopAllPlayers();
                }
            }
        });

        XposedHelpers.findAndHookMethod(hooked_class, "onDisconnected", CameraDevice.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                // Only swallow Android cameraserver background/lock-screen revocation;
                // let foreground disconnects propagate cleanly.
                boolean bgOrLocked = ScreenKeepAwake.isBackgroundOrLocked(toast_content);
                if (bgOrLocked && !isModuleDisabled() && (hasActiveVirtualVideo() || hasValidReaderSurface())) {
                    MediaSyncClock.markBackgroundInterrupted();
                    param.setResult(null);
                } else if (param.args[0] != null && param.args[0] == activeCameraDevice) {
                    activeCameraDevice = null;
                    stopAllPlayers();
                }
            }
        });
    }

    private void installCameraDeviceHooksOnce(Class<?> devCls) {
        if (devCls == null || !hookedCameraDeviceClasses.add(devCls)) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(devCls, "close", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                    if (paramd.thisObject != null && paramd.thisObject == activeCameraDevice) {
                        activeCameraDevice = null;
                        boolean bgOrLocked = ScreenKeepAwake.isBackgroundOrLocked(toast_content);
                        if (bgOrLocked && !isModuleDisabled()) {
                            MediaSyncClock.markBackgroundInterrupted();
                            if (hasValidReaderSurface() && hasActiveVirtualVideo()) {
                                // Accidental background/lock: hardware camera closed but ImageReader
                                // is still alive; keep VideoToFrames + audio running seamlessly!
                                need_recreate = true;
                                is_first_hook_build = true;
                                return;
                            }
                        } else {
                            MediaSyncClock.clearBackgroundInterrupted();
                        }
                        stopAllPlayers();
                        c2_preview_Surfcae_1 = null;
                        c2_reader_Surfcae_1 = null;
                        c2_reader_Surfcae = null;
                        c2_preview_Surfcae = null;
                        synchronized (c2_reader_surfaces) { c2_reader_surfaces.clear(); }
                        need_recreate = true;
                        is_first_hook_build = true;
                    }
                }
            });
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(devCls, "createCaptureSession", List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                    if (paramd.args[0] != null && !isModuleDisabled() && new File(video_path + "virtual.mp4").exists()) {
                        paramd.args[0] = Arrays.asList(create_virtual_surface());
                        if (paramd.args[1] != null) {
                            process_camera2Session_callback((CameraCaptureSession.StateCallback) paramd.args[1]);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                XposedHelpers.findAndHookMethod(devCls, "createCaptureSessionByOutputConfigurations", List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        super.beforeHookedMethod(param);
                        if (param.args[0] != null && !isModuleDisabled() && new File(video_path + "virtual.mp4").exists()) {
                            outputConfiguration = new OutputConfiguration(create_virtual_surface());
                            param.args[0] = Arrays.asList(outputConfiguration);
                            if (param.args[1] != null) {
                                process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[1]);
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }

        try {
            XposedHelpers.findAndHookMethod(devCls, "createConstrainedHighSpeedCaptureSession", List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    super.beforeHookedMethod(param);
                    if (param.args[0] != null && !isModuleDisabled() && new File(video_path + "virtual.mp4").exists()) {
                        param.args[0] = Arrays.asList(create_virtual_surface());
                        if (param.args[1] != null) {
                            process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[1]);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                XposedHelpers.findAndHookMethod(devCls, "createReprocessableCaptureSession", InputConfiguration.class, List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        super.beforeHookedMethod(param);
                        if (param.args[1] != null && !isModuleDisabled() && new File(video_path + "virtual.mp4").exists()) {
                            param.args[1] = Arrays.asList(create_virtual_surface());
                            if (param.args[2] != null) {
                                process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[2]);
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                XposedHelpers.findAndHookMethod(devCls, "createReprocessableCaptureSessionByConfigurations", InputConfiguration.class, List.class, CameraCaptureSession.StateCallback.class, Handler.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        super.beforeHookedMethod(param);
                        if (param.args[1] != null && !isModuleDisabled() && new File(video_path + "virtual.mp4").exists()) {
                            outputConfiguration = new OutputConfiguration(create_virtual_surface());
                            param.args[1] = Arrays.asList(outputConfiguration);
                            if (param.args[2] != null) {
                                process_camera2Session_callback((CameraCaptureSession.StateCallback) param.args[2]);
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                XposedHelpers.findAndHookMethod(devCls, "createCaptureSession", SessionConfiguration.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                        super.beforeHookedMethod(param);
                        if (param.args[0] != null && !isModuleDisabled() && new File(video_path + "virtual.mp4").exists()) {
                            sessionConfiguration = (SessionConfiguration) param.args[0];
                            outputConfiguration = new OutputConfiguration(create_virtual_surface());
                            fake_sessionConfiguration = new SessionConfiguration(sessionConfiguration.getSessionType(),
                                    Arrays.asList(outputConfiguration),
                                    sessionConfiguration.getExecutor(),
                                    sessionConfiguration.getStateCallback());
                            param.args[0] = fake_sessionConfiguration;
                            process_camera2Session_callback(sessionConfiguration.getStateCallback());
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }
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
                    if (VcamConfig.isDisabled()) {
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
                    if (VcamConfig.isDisabled()) {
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
        Class<?> preview_cb_class = param.args[0].getClass();
        if (!hookedPreviewCallbackClasses.add(preview_cb_class)) {
            return;
        }
        XposedHelpers.findAndHookMethod(preview_cb_class, "onPreviewFrame", byte[].class, android.hardware.Camera.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam paramd) throws Throwable {
                if (paramd.args[0] == null || paramd.args[1] == null) return;
                if (VcamConfig.isDisabled() || !new File(video_path + "virtual.mp4").exists()) {
                    return;
                }
                Camera localcam = (android.hardware.Camera) paramd.args[1];
                byte[] dst = (byte[]) paramd.args[0];
                if (localcam.equals(camera_onPreviewFrame)) {
                    byte[] src = data_buffer;
                    if (src != null && src.length > 1) {
                        System.arraycopy(src, 0, dst, 0, Math.min(src.length, dst.length));
                    }
                } else {
                    camera_callback_calss = preview_cb_class;
                    camera_onPreviewFrame = localcam;
                    try {
                        mwidth = camera_onPreviewFrame.getParameters().getPreviewSize().width;
                        mhight = camera_onPreviewFrame.getParameters().getPreviewSize().height;
                    } catch (Throwable ignored) {}
                    if (hw_decode_obj != null) {
                        try { hw_decode_obj.stopDecode(); } catch (Throwable ignored) {}
                    }
                    long startUs = prepareVideoSessionStart();
                    hw_decode_obj = new VideoToFrames();
                    hw_decode_obj.setSaveFrames("", OutputImageFormat.NV21);
                    hw_decode_obj.setStartPositionUs(startUs);
                    hw_decode_obj.decode(video_path + "virtual.mp4");
                    AudioInjector.onVideoStarted();
                    LocalSoundPlayer.onVideoStarted();
                    ScreenKeepAwake.onVideoStarted();
                    PlaybackOverlay.onVideoStarted();
                    byte[] src = data_buffer;
                    if (src != null && src.length > 1) {
                        System.arraycopy(src, 0, dst, 0, Math.min(src.length, dst.length));
                    }
                }
            }
        });
    }

    private void process_camera2Session_callback(CameraCaptureSession.StateCallback callback_calss){
        if (callback_calss == null){
            return;
        }
        if (!hookedSessionCallbackClasses.add(callback_calss.getClass())) {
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

