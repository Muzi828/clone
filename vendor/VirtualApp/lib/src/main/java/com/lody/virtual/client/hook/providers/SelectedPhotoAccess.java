package com.lody.virtual.client.hook.providers;

import android.content.Context;
import android.database.MatrixCursor;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Only materialized photo copies; never consults the real MediaStore or saved URI grants. */
public final class SelectedPhotoAccess {
    private SelectedPhotoAccess() { }

    public static File storage(Context context, int userId) {
        if (userId < 0) throw new IllegalArgumentException("Invalid virtual user");
        return new File(context.getFilesDir(), "spaces/" + userId);
    }

    public static File pictures(Context context, int userId) {
        return new File(storage(context, userId), "Pictures");
    }

    public static String mime(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".webp")) return "image/webp";
        if (name.endsWith(".gif")) return "image/gif";
        if (name.endsWith(".heic") || name.endsWith(".heif")) return "image/heic";
        return null;
    }

    public static List<File> list(Context context, int userId) {
        File dir = pictures(context, userId);
        List<File> result = new ArrayList<>();
        File[] entries = dir.listFiles();
        if (entries == null) return result;
        try {
            File canonicalDir = dir.getCanonicalFile();
            for (File file : entries) {
                // No traversal, symlinks to other clones, directories, or unrecognized files.
                if (file.isFile() && mime(file) != null &&
                        canonicalDir.equals(file.getCanonicalFile().getParentFile())) {
                    result.add(file);
                }
            }
        } catch (IOException ignored) { return new ArrayList<>(); }
        Collections.sort(result, (left, right) -> Long.compare(right.lastModified(), left.lastModified()));
        return result;
    }

    public static long id(File file) {
        try {
            String scope = file.getParentFile().getParentFile().getName();
            byte[] hash = MessageDigest.getInstance("SHA-256").digest((scope + "/" + file.getName()).getBytes(StandardCharsets.UTF_8));
            long result = 0;
            for (int i = 0; i < 8; i++) result = (result << 8) | (hash[i] & 255L);
            return (result & Long.MAX_VALUE) | 1L;
        } catch (Exception error) { throw new IllegalStateException(error); }
    }

    public static Uri uri(File file) {
        return Uri.parse("content://media/external/images/media/" + id(file));
    }

    private static boolean imageCollection(Uri uri) {
        if (uri == null || !"media".equals(uri.getAuthority())) return false;
        List<String> p = uri.getPathSegments();
        return p.size() >= 2 && !"internal".equals(p.get(0)) &&
                ("file".equals(p.get(1)) || (p.size() >= 3 &&
                        "images".equals(p.get(1)) && "media".equals(p.get(2))));
    }

    private static Long requestedId(Uri uri) {
        if (!imageCollection(uri)) return null;
        List<String> p = uri.getPathSegments();
        int collectionSize = "file".equals(p.get(1)) ? 2 : 3;
        if (p.size() == collectionSize + 1) {
            try { return Long.parseLong(p.get(p.size() - 1)); }
            catch (NumberFormatException ignored) { return -1L; }
        }
        return p.size() == collectionSize ? null : -1L;
    }

    public static File resolve(Context context, int userId, Uri uri) throws FileNotFoundException {
        if (!imageCollection(uri)) throw new FileNotFoundException("Only selected photos are available");
        Long requested = requestedId(uri);
        if (requested != null) {
            for (File file : list(context, userId)) if (id(file) == requested) return file;
        }
        throw new FileNotFoundException("Photo is not selected for this clone");
    }

    public static ParcelFileDescriptor open(Context context, int userId, Uri uri) throws FileNotFoundException {
        return ParcelFileDescriptor.open(resolve(context, userId, uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    public static MatrixCursor query(Context context, int userId, Uri uri, String[] projection,
                                     String selection, String[] selectionArgs) {
        String[] cols = projection == null ? new String[]{"_id", "_display_name", "_size", "mime_type", "_data"} : projection;
        MatrixCursor cursor = new MatrixCursor(cols);
        if (!imageCollection(uri)) return cursor;
        Long requested = requestedId(uri);
        if (selection != null && selection.replace(" ", "").equalsIgnoreCase("_id=?")) {
            if (selectionArgs == null || selectionArgs.length != 1) return cursor;
            try { requested = Long.parseLong(selectionArgs[0]); }
            catch (NumberFormatException ignored) { return cursor; }
        }
        for (File file : list(context, userId)) {
            long id = id(file);
            if (requested != null && id != requested) continue;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : cols) {
                Object value = null;
                switch (column) {
                    case "_id": value = id; break;
                    case "_data": value = file.getAbsolutePath(); break;
                    case "_display_name": case "title": value = file.getName(); break;
                    case "_size": value = file.length(); break;
                    case "mime_type": value = mime(file); break;
                    case "date_added": case "date_modified": value = file.lastModified() / 1000; break;
                    case "datetaken": value = file.lastModified(); break;
                    case "media_type": value = 1; break;
                    case "width": value = bounds.outWidth; break;
                    case "height": value = bounds.outHeight; break;
                    case "orientation": case "is_pending": case "is_trashed": value = 0; break;
                    case "bucket_id": value = userId; break;
                    case "bucket_display_name": value = "已授权图片"; break;
                    case "relative_path": value = "Pictures/"; break;
                }
                row.add(value);
            }
        }
        return cursor;
    }
}
