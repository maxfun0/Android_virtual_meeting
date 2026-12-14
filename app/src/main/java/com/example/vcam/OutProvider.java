package com.example.vcam;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves virtual.mp4, 1000.bmp, and switch flags (mic-audio.jpg / disable.jpg)
 * to hooked target apps and their sub-processes without requiring storage permissions.
 */
public class OutProvider extends ContentProvider {

    private File materialFile(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null || (!name.equals("virtual.mp4")
                && !name.equals("1000.bmp")
                && !name.equals("mic-audio.jpg")
                && !name.equals("disable.jpg"))) {
            return null;
        }
        if (getContext() != null) {
            File internal = new File(getContext().getFilesDir(), "out/" + name);
            if (internal.exists()) return internal;
        }
        return new File(Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/DCIM/Camera1/" + name);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = materialFile(uri);
        if (f == null || !f.exists()) {
            throw new FileNotFoundException(uri.toString());
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File f = materialFile(uri);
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
        if ("mic-audio.jpg".equals(name) || "disable.jpg".equals(name)) return "image/jpeg";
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
