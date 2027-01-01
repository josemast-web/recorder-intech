package com.grabadorinterno.app;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/** Puntos de recuperación privados. No reinicia el codificador en los cortes. */
final class CaptureStore implements AutoCloseable {
    private static final String TAG = "CaptureStore";
    private static final long PERIOD_US = 60_000_000L;
    private final File pending;
    private final File parts;
    private final long period;
    private final MediaCodec.BufferInfo local = new MediaCodec.BufferInfo();
    private MediaFormat format;
    private MediaMuxer current;
    private int track;
    private int number;
    private long firstUs;

    CaptureStore(Context context, Uri uri) throws IOException {
        this(context, uri, PERIOD_US);
    }

    CaptureStore(Context context, Uri uri, long period) throws IOException {
        this.period = period;
        File file = new File(PrivateAudio.directory(context), uri.getLastPathSegment());
        pending = PrivateAudio.pending(file);
        parts = chunks(file);
        if (!pending.isFile() || !parts.mkdir()) throw new IOException("No se pudo preparar la grabación.");
    }

    private static File chunks(File file) { return new File(file.getPath() + ".chunks"); }

    void configure(MediaFormat output) { format = output; }

    void write(ByteBuffer packet, MediaCodec.BufferInfo info) throws IOException {
        if (current != null && info.presentationTimeUs - firstUs >= period) seal();
        if (current == null) {
            File next = new File(parts, String.format(Locale.ROOT, "%08d.m4a", number++));
            current = new MediaMuxer(next.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            track = current.addTrack(format);
            current.start();
            firstUs = info.presentationTimeUs;
        }
        local.set(info.offset, info.size, Math.max(0, info.presentationTimeUs - firstUs), info.flags);
        current.writeSampleData(track, packet, local);
    }

    private void seal() {
        MediaMuxer closing = current;
        current = null;
        if (closing == null) return;
        try { closing.stop(); } finally { closing.release(); }
    }

    @Override public void close() {
        try { seal(); } catch (RuntimeException e) { Log.w(TAG, "No se cerró el último tramo", e); }
    }

    void finish() throws IOException {
        seal();
        assemble(parts, pending, false);
    }

    private static void move(File from, File to) throws IOException {
        try { Os.rename(from.getPath(), to.getPath()); }
        catch (ErrnoException e) { throw new IOException("No se pudo consolidar el audio.", e); }
    }

    static boolean playable(File f) {
        if (!f.isFile() || f.length() == 0) return false;
        MediaExtractor e = new MediaExtractor();
        try {
            e.setDataSource(f.getPath());
            if (e.getTrackCount() != 1) return false;
            MediaFormat fmt = e.getTrackFormat(0);
            if (!MediaFormat.MIMETYPE_AUDIO_AAC.equals(fmt.getString(MediaFormat.KEY_MIME))
                    || !fmt.containsKey(MediaFormat.KEY_DURATION) || fmt.getLong(MediaFormat.KEY_DURATION) <= 0)
                return false;
            e.selectTrack(0);
            ByteBuffer data = ByteBuffer.allocate(65536);
            if (e.readSampleData(data, 0) <= 0) return false;
            e.seekTo(fmt.getLong(MediaFormat.KEY_DURATION) - 1, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            data.clear();
            return e.readSampleData(data, 0) > 0;
        } catch (IOException | RuntimeException bad) {
            return false;
        } finally { e.release(); }
    }

    private static File[] segments(File dir) {
        File[] files = dir.listFiles(f -> f.getName().matches("[0-9]{8}\\.m4a"));
        if (files == null) return new File[0];
        Arrays.sort(files, Comparator.comparing(File::getName));
        return files;
    }

    static boolean fits(long available, long size) {
        return available > 0 && (size <= 0 || size <= available - 1024L * 1024);
    }

    private static void assemble(File dir, File part, boolean recovering) throws IOException {
        if (playable(part)) return; // El renombrado final pudo fallar tras cerrar un archivo válido.
        File[] all = segments(dir);
        File[] valid = Arrays.stream(all).filter(file -> {
            boolean readable = playable(file);
            if (recovering) Log.i(TAG, "segment=" + file.getName()
                    + (readable ? " result=readable" : " result=incomplete"));
            return readable;
        }).toArray(File[]::new);
        if (valid.length == 0 || (!recovering && valid.length != all.length))
            throw new IOException("Faltan tramos de audio válidos.");
        if (valid.length == 1) {
            move(valid[0], part);
            return;
        }
        long required = Arrays.stream(valid).mapToLong(File::length).sum() + 1024L * 1024;
        long free = dir.getUsableSpace();
        if (!fits(free, required - 1024L * 1024)) {
            Log.w(TAG, "result=pending required_bytes=" + required + " available_bytes=" + free);
            throw new IOException("Espacio insuficiente para unir los tramos.");
        }
        File temp = new File(dir, "joined.tmp");
        try {
            join(valid, temp);
            if (!playable(temp)) throw new IOException("No se pudo validar la copia.");
            move(temp, part);
        } finally {
            if (temp.exists() && !temp.delete()) Log.w(TAG, "Copia temporal pendiente.");
        }
    }

    // Los tramos proceden del mismo codificador AAC-LC. Copiar paquetes sin recomprimir.
    private static void join(File[] files, File temp) throws IOException {
        MediaMuxer mux = new MediaMuxer(temp.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        try {
            ByteBuffer packet = ByteBuffer.allocateDirect(65536);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int output = -1;
            long frames = 0;
            for (File file : files) {
                MediaExtractor e = new MediaExtractor();
                try {
                    e.setDataSource(file.getPath());
                    MediaFormat fmt = e.getTrackFormat(0);
                    if (output < 0) {
                        fmt.removeKey(MediaFormat.KEY_DURATION);
                        output = mux.addTrack(fmt);
                        mux.start();
                    }
                    e.selectTrack(0);
                    int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    do {
                        packet.clear();
                        int size = e.readSampleData(packet, 0);
                        if (size <= 0) throw new IOException("Tramo incompleto.");
                        info.set(0, size, frames * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                        mux.writeSampleData(output, packet, info);
                        frames += 1024;
                    } while (e.advance());
                } finally { e.release(); }
            }
            mux.stop();
        } finally { mux.release(); }
    }

    // Solo limpiar tras publicar, o cuando no se llegó a grabar ninguna muestra.
    private static void clearChunks(File dir) {
        if (!dir.exists()) return;
        for (File entry : segments(dir)) {
            if (!entry.delete()) Log.w(TAG, "Tramo pendiente de limpieza.");
        }
        new File(dir, "joined.tmp").delete();
        dir.delete();
    }

    static void publish(Context context, Uri uri) throws IOException {
        RecordingFiles.publish(context.getContentResolver(), uri);
        clearChunks(chunks(new File(PrivateAudio.directory(context), uri.getLastPathSegment())));
    }

    static void interrupted(Context context, Uri uri, boolean discardEmptyTest) {
        File file = new File(PrivateAudio.directory(context), uri.getLastPathSegment());
        try {
            if (file.isFile()) return;
            File dir = chunks(file);
            if (discardEmptyTest || (PrivateAudio.pending(file).length() == 0
                    && Arrays.stream(segments(dir)).noneMatch(p -> p.length() > 0))) {
                clearChunks(dir);
                context.getContentResolver().delete(uri, null, null);
            }
        } catch (RuntimeException failure) {
            Log.w(TAG, "Quedó un archivo pendiente", failure);
        } finally { PrivateAudio.writing.remove(file.getName()); }
    }

    record Recovery(int recovered, int pending) {}

    /** También reconoce archivos .part que quedaron al cerrar la versión 4.0. */
    static synchronized Recovery recover(Context context) {
        File dir = PrivateAudio.directory(context);
        File[] paths = dir.listFiles();
        int count = 0, waiting = 0;
        if (paths == null) return new Recovery(0, 0);
        for (File path : paths) {
            String name = path.getName();
            if (!name.matches("[a-f0-9-]{36}\\.m4a\\.(part|chunks)")) continue;
            File file = new File(dir, name.substring(0, name.lastIndexOf('.')));
            if (PrivateAudio.writing.contains(file.getName())) continue;
            if (name.endsWith(".chunks")) {
                if (file.isFile()) clearChunks(path);
                continue;
            }
            if (!path.isFile() || file.exists()) continue;
            try {
                File[] inputs = segments(chunks(file));
                if (!playable(path)) assemble(chunks(file), path, true);
                if (!playable(path)) throw new IOException("Sin audio válido");
                var prefs = context.getSharedPreferences("clips", 0);
                String title = prefs.getString(file.getName(), "Audio.m4a");
                if (!title.startsWith("Recuperada · "))
                    prefs.edit().putString(file.getName(), "Recuperada · " + title).apply();
                publish(context, PrivateAudio.uri(file));
                Log.i(TAG, "recovery=published inputs=" + inputs.length);
                count++;
            } catch (IOException | RuntimeException failure) {
                waiting++;
                Log.w(TAG, "Conservado para recuperación", failure);
            }
        }
        return new Recovery(count, waiting);
    }
}
