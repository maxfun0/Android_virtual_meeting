package com.example.vcam;

import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Renders the virtual video into the local preview surface rotated
 *  90 degrees, compensating Tencent's preview rotation when sensor
 *  spoofing is on. The sent (reader) stream is untouched. */
public class PreviewRotator implements SurfaceTexture.OnFrameAvailableListener {
    private final Surface target;
    private final String path;
    private final boolean silent;
    private Thread thread;
    private volatile boolean running;
    private SurfaceTexture surfaceTexture;
    private MediaPlayer player;
    private final Object frameLock = new Object();
    private boolean frameAvailable;

    public PreviewRotator(Surface target, String path, boolean silent) {
        this.target = target;
        this.path = path;
        this.silent = silent;
    }

    public void start() {
        running = true;
        thread = new Thread(this::run, "preview-rotator");
        thread.start();
    }

    public void stop() {
        running = false;
        synchronized (frameLock) { frameLock.notifyAll(); }
        if (thread != null) {
            thread.interrupt();
        }
    }

    @Override public void onFrameAvailable(SurfaceTexture st) {
        synchronized (frameLock) {
            frameAvailable = true;
            frameLock.notifyAll();
        }
    }

    private void run() {
        try {
            runInternal();
        } catch (Throwable ignored) {
        }
    }

    private void runInternal() {
        if (target == null || !target.isValid()) return;
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == null || display == EGL14.EGL_NO_DISPLAY) return;
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return;
        int[] configAttribs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] numConfigs = new int[1];
        if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)
                || numConfigs[0] <= 0 || configs[0] == null) {
            EGL14.eglTerminate(display);
            return;
        }
        int[] contextAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        EGLContext context = EGL14.eglCreateContext(display, configs[0],
                EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
        int[] surfaceAttribs = {EGL14.EGL_NONE};
        if (context == null || context == EGL14.EGL_NO_CONTEXT || !target.isValid()) {
            if (context != null && context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context);
            }
            EGL14.eglTerminate(display);
            return;
        }
        EGLSurface eglSurface = EGL14.eglCreateWindowSurface(display, configs[0],
                target, surfaceAttribs, 0);
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
            if (context != null && context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context);
            }
            EGL14.eglTerminate(display);
            return;
        }
        if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
            EGL14.eglDestroySurface(display, eglSurface);
            EGL14.eglDestroyContext(display, context);
            EGL14.eglTerminate(display);
            return;
        }

        int[] textures = new int[1];
        GLES20.glGenTextures(1, textures, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        surfaceTexture = new SurfaceTexture(textures[0]);
        surfaceTexture.setOnFrameAvailableListener(this);
        Surface input = new Surface(surfaceTexture);
        try {
            player = new MediaPlayer();
            player.setOnErrorListener((mp, what, extra) -> {
                running = false;
                return true;
            });
            player.setSurface(input);
            if (silent) player.setVolume(0, 0);
            player.setLooping(false);
            player.setDataSource(path);
            player.prepare();
            long syncMs = MediaSyncClock.getCurrentPositionUs() / 1000L;
            if (syncMs > 100 && syncMs < player.getDuration()) {
                player.seekTo((int) syncMs);
            }
            player.start();
        } catch (Exception e) {
            cleanup(display, eglSurface, context, input);
            return;
        }

        int program = buildProgram();
        int posLoc = GLES20.glGetAttribLocation(program, "aPosition");
        int texLoc = GLES20.glGetAttribLocation(program, "aTexCoord");
        int mvpLoc = GLES20.glGetUniformLocation(program, "uMVPMatrix");
        int texMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix");
        float[] quad = {-1, -1, 1, -1, -1, 1, 1, 1};
        float[] tex = {0, 0, 1, 0, 0, 1, 1, 1};
        FloatBuffer quadBuf = buffer(quad);
        FloatBuffer texBuf = buffer(tex);
        float[] texMatrix = new float[16];
        // Rotate +90 degrees around Z: (x,y) -> (-y,x)
        float[] mvp = {
                0, 1, 0, 0,
                -1, 0, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1};

        while (running) {
            synchronized (frameLock) {
                if (!frameAvailable) {
                    try { frameLock.wait(500); } catch (InterruptedException ignored) {}
                }
                frameAvailable = false;
            }
            if (!running) break;
            try {
                surfaceTexture.updateTexImage();
                surfaceTexture.getTransformMatrix(texMatrix);
            } catch (Exception e) {
                break;
            }
            int[] w = new int[1];
            int[] h = new int[1];
            EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_WIDTH, w, 0);
            EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_HEIGHT, h, 0);
            GLES20.glViewport(0, 0, w[0], h[0]);
            GLES20.glClearColor(0, 0, 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glUseProgram(program);
            GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvp, 0);
            GLES20.glUniformMatrix4fv(texMatrixLoc, 1, false, texMatrix, 0);
            GLES20.glEnableVertexAttribArray(posLoc);
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quadBuf);
            GLES20.glEnableVertexAttribArray(texLoc);
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0]);
            if (!target.isValid()) break;
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            if (!EGL14.eglSwapBuffers(display, eglSurface)) break;
        }
        cleanup(display, eglSurface, context, input);
    }

    private void cleanup(EGLDisplay display, EGLSurface surface,
                         EGLContext context, Surface input) {
        try { if (player != null) { player.stop(); player.release(); } } catch (Exception ignored) {}
        try { input.release(); } catch (Exception ignored) {}
        try { if (surfaceTexture != null) surfaceTexture.release(); } catch (Exception ignored) {}
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        EGL14.eglDestroySurface(display, surface);
        EGL14.eglDestroyContext(display, context);
        EGL14.eglTerminate(display);
    }

    private FloatBuffer buffer(float[] data) {
        ByteBuffer bb = ByteBuffer.allocateDirect(data.length * 4);
        bb.order(ByteOrder.nativeOrder());
        FloatBuffer fb = bb.asFloatBuffer();
        fb.put(data);
        fb.position(0);
        return fb;
    }

    private int buildProgram() {
        String vs = "attribute vec4 aPosition;\n"
                + "attribute vec2 aTexCoord;\n"
                + "uniform mat4 uMVPMatrix;\n"
                + "uniform mat4 uTexMatrix;\n"
                + "varying vec2 vTexCoord;\n"
                + "void main() {\n"
                + "  gl_Position = uMVPMatrix * aPosition;\n"
                + "  vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;\n"
                + "}\n";
        String fs = "#extension GL_OES_EGL_image_external : require\n"
                + "precision mediump float;\n"
                + "varying vec2 vTexCoord;\n"
                + "uniform samplerExternalOES sTexture;\n"
                + "void main() { gl_FragColor = texture2D(sTexture, vTexCoord); }\n";
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, v);
        GLES20.glAttachShader(program, f);
        GLES20.glLinkProgram(program);
        return program;
    }

    private int compile(int type, String src) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        return shader;
    }
}
