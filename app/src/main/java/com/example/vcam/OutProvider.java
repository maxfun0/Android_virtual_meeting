package com.example.vcam;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves imported media (virtual.mp4 / 1000.bmp), live module switch states,
 * and persisted playback progress backed by SharedPreferences ("vcam_prefs").
 */
public class OutProvider extends ContentProvider {

    public static final String PREFS_NAME = "vcam_prefs";
    public static final String KEY_DISABLED = "disabled";
    public static final String KEY_PLAY_SOUND = "play_sound";
    public static final String KEY_MIC_ENABLED = "mic_enabled";
    public static final String KEY_SENSOR_LAND = "sensor_land";
    public static final String KEY_PREVIEW_ROTATE = "preview_rotate";
    public static final String KEY_RESUME_PROGRESS = "resume_progress";
    public static final String KEY_SAVED_POS_US = "saved_pos_us";

    private File findMediaFile(String name) {
        if (name == null || (!name.equals("virtual.mp4") && !name.equals("1000.bmp"))) {
            return null;
        }
        if (getContext() != null) {
            File internal = new File(getContext().getFilesDir(), "out/" + name);
            if (internal.exists() && internal.length() > 0) return internal;
        }
        File dcim = new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/DCIM/Camera1/" + name);
        return dcim.exists() ? dcim : null;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (getContext() == null) return super.call(method, arg, extras);
        if ("getFlags".equals(method)) {
            SharedPreferences sp = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            Bundle b = new Bundle();
            b.putBoolean(KEY_DISABLED, sp.getBoolean(KEY_DISABLED, false));
            b.putBoolean(KEY_PLAY_SOUND, sp.getBoolean(KEY_PLAY_SOUND, false));
            b.putBoolean(KEY_MIC_ENABLED, sp.getBoolean(KEY_MIC_ENABLED, false));
            b.putBoolean(KEY_SENSOR_LAND, sp.getBoolean(KEY_SENSOR_LAND, false));
            b.putBoolean(KEY_PREVIEW_ROTATE, sp.getBoolean(KEY_PREVIEW_ROTATE, false));
            b.putBoolean(KEY_RESUME_PROGRESS, sp.getBoolean(KEY_RESUME_PROGRESS, false));
            b.putLong(KEY_SAVED_POS_US, sp.getLong(KEY_SAVED_POS_US, 0L));
            b.putBoolean("has_video", findMediaFile("virtual.mp4") != null);
            return b;
        }
        if ("setDisabled".equals(method)) {
            boolean disabled = extras != null
                    ? extras.getBoolean(KEY_DISABLED, false)
                    : "true".equalsIgnoreCase(arg);
            getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DISABLED, disabled)
                    .commit();
            try {
                Intent i = new Intent(VcamConfig.ACTION_CONFIG_CHANGED);
                i.setPackage("com.tencent.wemeet.app");
                getContext().sendBroadcast(i);
            } catch (Throwable ignored) {}
            try {
                getContext().sendBroadcast(new Intent(VcamConfig.ACTION_CONFIG_CHANGED));
            } catch (Throwable ignored) {}
            Bundle res = new Bundle();
            res.putBoolean(KEY_DISABLED, disabled);
            return res;
        }
        if ("setPreviewRotate".equals(method)) {
            boolean enabled = extras != null
                    ? extras.getBoolean(KEY_PREVIEW_ROTATE, false)
                    : "true".equalsIgnoreCase(arg);
            getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_PREVIEW_ROTATE, enabled)
                    .commit();
            try {
                Intent i = new Intent(VcamConfig.ACTION_CONFIG_CHANGED);
                i.setPackage("com.tencent.wemeet.app");
                getContext().sendBroadcast(i);
            } catch (Throwable ignored) {}
            try {
                getContext().sendBroadcast(new Intent(VcamConfig.ACTION_CONFIG_CHANGED));
            } catch (Throwable ignored) {}
            Bundle res = new Bundle();
            res.putBoolean(KEY_PREVIEW_ROTATE, enabled);
            return res;
        }
        if ("saveProgress".equals(method)) {
            long posUs = 0L;
            if (extras != null) {
                posUs = extras.getLong(KEY_SAVED_POS_US, 0L);
            } else if (arg != null) {
                try {
                    posUs = Long.parseLong(arg);
                } catch (NumberFormatException ignored) {
                }
            }
            if (posUs < 0L) posUs = 0L;
            getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_SAVED_POS_US, posUs)
                    .apply();
            return new Bundle();
        }
        return super.call(method, arg, extras);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = findMediaFile(uri.getLastPathSegment());
        if (f == null || !f.exists()) {
            throw new FileNotFoundException(uri.toString());
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File f = findMediaFile(uri.getLastPathSegment());
        MatrixCursor cursor = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        if (f != null && f.exists()) {
            cursor.addRow(new Object[]{f.getName(), f.length()});
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if ("1000.bmp".equals(name)) return "image/bmp";
        return "video/mp4";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
