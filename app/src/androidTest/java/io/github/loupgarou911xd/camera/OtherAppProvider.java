// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.loupgarou911xd.camera;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileNotFoundException;

/** Written in Java because its process has no Kotlin library. "/refused" cannot be written. */
public final class OtherAppProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if ("refused".equals(uri.getLastPathSegment())) throw new FileNotFoundException("Refused");
        File file = new File(getContext().getCacheDir(), "received");
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public int delete(Uri uri, String selection, String[] arguments) {
        return new File(getContext().getCacheDir(), "received").delete() ? 1 : 0;
    }

    @Override
    public Cursor query(Uri uri, String[] columns, String selection, String[] arguments, String order) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] arguments) {
        return 0;
    }
}
