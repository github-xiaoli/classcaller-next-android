package com.xiaoli.xhzx.classcaller.prov;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;

/**
 * 只对外暴露一个文件：files/update.apk，给系统安装器读（Android 7+ 不能再用 file://）。
 */
public class UpdateProvider extends ContentProvider {
    public static final String AUTHORITY = "com.xiaoli.xhzx.classcaller.update";

    public static Uri uriFor() {
        return Uri.parse("content://" + AUTHORITY + "/update.apk");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File file() {
        return new File(getContext().getFilesDir(), "update.apk");
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) {
        try {
            return ParcelFileDescriptor.open(file(), ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        File f = file();
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{f.getName(), f.length()});
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
