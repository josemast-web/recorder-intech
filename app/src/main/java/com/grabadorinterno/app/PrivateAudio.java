package com.grabadorinterno.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

// Private to this UID. A recipient can only read the URI explicitly granted by the share sheet.
public final class PrivateAudio extends ContentProvider {
    static final String AUTH = "com.grabadorinterno.app.audio";
    private static final Uri ROOT = Uri.parse("content://" + AUTH);
    static File directory(Context context) {
        return new File(context.getNoBackupFilesDir(), "recordings");
    }
    static boolean owns(Uri uri) { return AUTH.equals(uri.getAuthority()); }
    static Uri uri(File file) { return ROOT.buildUpon().appendPath(file.getName()).build(); }
    static File pending(File file) { return new File(file.getParentFile(), file.getName() + ".part"); }
    // El recuperador nunca toca una grabación, edición o importación en uso.
    static final java.util.Set<String> writing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static boolean internal() { return Binder.getCallingUid() == Process.myUid(); }

    private File resolve(Uri uri) {
        String name = uri.getLastPathSegment();
        if (!owns(uri) || uri.getPathSegments().size() != 1 || name == null
                || !name.matches("[a-f0-9-]{36}\\.m4a")) throw new SecurityException("URI no válida");
        return new File(directory(getContext()), name);
    }

    @Override public boolean onCreate() {
        File dir = directory(getContext());
        if (!dir.isDirectory() && !dir.mkdirs()) return false;
        return true;
    }

    static Uri create(Context context, String name) throws IOException {
        File dir = directory(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Sin almacenamiento privado");
        File file = new File(dir, UUID.randomUUID() + ".m4a");
        writing.add(file.getName());
        try {
            if (!pending(file).createNewFile()) throw new IOException("Archivo en uso");
        } catch (IOException | RuntimeException e) {
            writing.remove(file.getName());
            throw e;
        }
        context.getSharedPreferences("clips", 0).edit().putString(file.getName(), name).apply();
        return uri(file);
    }

    static void append(Context context, List<RecordingFiles.Entry> entries) {
        File[] files = directory(context).listFiles(f -> f.getName().endsWith(".m4a"));
        if (files == null) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        var prefs = context.getSharedPreferences("clips", 0);
        for (File f : files) {
            String id = f.getName();
            entries.add(new RecordingFiles.Entry(uri(f), prefs.getString(id, "Audio.m4a"),
                    prefs.getLong(id + ".ms", 0), f.length()));
        }
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        if (mode.equals("r")) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        if (!internal() || file.exists() || !pending(file).exists()) throw new SecurityException();
        return ParcelFileDescriptor.open(pending(file), ParcelFileDescriptor.MODE_READ_WRITE);
    }

    @Override public String getType(Uri uri) { return RecordingFiles.MIME; }
    @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String sort) {
        File file = resolve(uri);
        if (projection == null) projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor result = new MatrixCursor(projection);
        if (file.isFile()) {
            var row = result.newRow();
            for (String column : projection) {
                if (OpenableColumns.DISPLAY_NAME.equals(column))
                    row.add(getContext().getSharedPreferences("clips", 0).getString(file.getName(), "Audio.m4a"));
                else if (OpenableColumns.SIZE.equals(column)) row.add(file.length());
                else row.add(null);
            }
        }
        return result;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
        if (!internal()) throw new SecurityException();
        File file = resolve(uri);
        File part = pending(file);
        if (!part.isFile() || file.exists()) return 0;
        long duration = 0;
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(part.getPath());
            duration = Long.parseLong(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
        } catch (RuntimeException | IOException ignored) { }
        if (!part.renameTo(file)) return 0;
        writing.remove(file.getName());
        getContext().getSharedPreferences("clips", 0).edit().putLong(file.getName()+".ms", duration).apply();
        return 1;
    }
    @Override public int delete(Uri uri, String where, String[] args) {
        if (!internal()) throw new SecurityException();
        File file = resolve(uri);
        if (!(file.delete() || pending(file).delete())) return 0;
        writing.remove(file.getName());
        getContext().getSharedPreferences("clips", 0).edit().remove(file.getName()).remove(file.getName()+".ms").remove(file.getName()+".signals").apply();
        return 1;
    }
}
