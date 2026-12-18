package com.grabadorinterno.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class RecordingFiles {
    static final String MIME = "audio/mp4";
    private static final String DIRECTORY = Environment.DIRECTORY_MUSIC + "/Grabador Interno/";
    private static final Uri COLLECTION = MediaStore.Audio.Media.getContentUri(
            MediaStore.VOLUME_EXTERNAL_PRIMARY);

    record Entry(Uri uri, String name, long durationMs, long bytes) {}

    static Uri create(Context context, String prefix) throws IOException {
        String time = LocalDateTime.now().format(
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss", Locale.ROOT));
        return PrivateAudio.create(context, prefix + " " + time + ".m4a");
    }

    static void publish(ContentResolver resolver, Uri uri) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Audio.Media.IS_PENDING, 0);
        if (resolver.update(uri, values, null, null) != 1) {
            throw new IOException("No se pudo guardar el archivo de audio.");
        }
    }

    static List<Entry> list(Context context) {
        ContentResolver resolver = context.getContentResolver();
        String id = MediaStore.Audio.Media._ID;
        List<Entry> files = new ArrayList<>();
        PrivateAudio.append(context, files);
        try (Cursor cursor = resolver.query(COLLECTION,
                new String[] {id, MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE},
                MediaStore.Audio.Media.RELATIVE_PATH + "=? AND " + MediaStore.Audio.Media.IS_PENDING + "=0",
                new String[] {DIRECTORY}, MediaStore.Audio.Media.DATE_ADDED + " DESC, " + id + " DESC")) {
            if (cursor == null) return files;
            while (cursor.moveToNext()) {
                files.add(new Entry(ContentUris.withAppendedId(COLLECTION, cursor.getLong(0)),
                        cursor.getString(1), cursor.getLong(2), cursor.getLong(3)));
            }
        }
        return files;
    }

    private RecordingFiles() {}
}
