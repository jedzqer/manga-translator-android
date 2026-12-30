package com.manga.translate;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;
import java.io.IOException;

// The provider runs in the test APK's own process and uses only platform classes.
public class PipePdfProvider extends ContentProvider {
    @Override public boolean onCreate() {
        return true;
    }

    @Override public String getType(Uri uri) {
        return uri.getPath().endsWith(".png") ? "image/png" : "application/pdf";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        MatrixCursor result = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME});
        result.addRow(new String[]{uri.getLastPathSegment()});
        return result;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        return openPipeHelper(uri, getType(uri), null, null, (pipe, ignored, type, opts, args) -> {
            PdfDocument pdf = new PdfDocument();
            try (ParcelFileDescriptor.AutoCloseOutputStream output =
                         new ParcelFileDescriptor.AutoCloseOutputStream(pipe)) {
                if ("image/png".equals(type)) {
                    android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                            10, 10, android.graphics.Bitmap.Config.ARGB_8888);
                    bitmap.eraseColor(0xff000000 | (uri.getPath().hashCode() & 0xffffff));
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
                    bitmap.recycle();
                    return;
                }
                PdfDocument.Page page = pdf.startPage(
                        new PdfDocument.PageInfo.Builder(3500, 3500, 1).create());
                pdf.finishPage(page);
                pdf.writeTo(output);
            } catch (IOException error) {
                throw new IllegalStateException("Could not write PDF fixture", error);
            } finally {
                pdf.close();
            }
        });
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
