package com.grabadorinterno.app;

import android.content.ContentResolver;
import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

final class AudioEditor {
    record Selection(long startMs, long endMs, boolean shorten, boolean noisy) {}
    record Preview(File file, long durationMs) {}
    private record Gap(long from, long to) {}

    private static final long MIN_PAUSE_US = 550_000;
    private static final long MARGIN_US = 90_000;

    static Preview prepare(Context context, Uri uri, Selection selection, IntConsumer progress)
            throws IOException {
        long start = selection.startMs() * 1000;
        long end = selection.endMs() * 1000;
        MediaExtractor extractor = new MediaExtractor();
        File temp = File.createTempFile("recorte-", ".m4a", context.getCacheDir());
        try {
            extractor.setDataSource(context, uri, null);
            if (extractor.getTrackCount() == 0) throw new IOException("El archivo está vacío.");
            MediaFormat format = extractor.getTrackFormat(0);
            if (!MediaFormat.MIMETYPE_AUDIO_AAC.equals(format.getString(MediaFormat.KEY_MIME))) {
                throw new IOException("Solo se pueden editar las grabaciones AAC.");
            }
            extractor.selectTrack(0);
            List<Gap> gaps = new ArrayList<>();
            if (selection.shorten()) {
                SilenceDetector detector = new SilenceDetector(end, selection.noisy(), gaps);
                decode(extractor, format, start, end, (time, pcm, rate, channels) -> detector.accept(time, pcm),
                        percent -> progress.accept(percent * 85 / 100));
                detector.finish();
            }
            checkCancelled();
            extractor.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            MediaMuxer muxer = new MediaMuxer(temp.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            try {
                int track = muxer.addTrack(format);
                muxer.start();
                int index = 0;
                int base = selection.shorten() ? 85 : 0;
                int lastProgress = -1;
                long frames = 0;
                ByteBuffer data = ByteBuffer.allocateDirect(65_536);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                // Copy original AAC-LC packets. Each represents 1024 frames per channel.
                while (extractor.getSampleTime() >= 0 && extractor.getSampleTime() < end) {
                    checkCancelled();
                    long time = extractor.getSampleTime();
                    while (index < gaps.size() && time >= gaps.get(index).to()) index++;
                    if (time >= start && (index == gaps.size() || time < gaps.get(index).from())) {
                        data.clear();
                        int size = extractor.readSampleData(data, 0);
                        if (size <= 0) throw new IOException("No se pudo leer el audio.");
                        info.set(0, size, frames * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                        muxer.writeSampleData(track, data, info);
                        frames += 1024;
                    }
                    int percent = base + (int) ((100 - base) * Math.max(0L, time - start) / (end - start));
                    if (percent != lastProgress) progress.accept(percent);
                    lastProgress = percent;
                    if (!extractor.advance()) break;
                }
                if (frames == 0) throw new IOException("Elige un intervalo más largo.");
                muxer.stop();
                return new Preview(temp, frames * 1000 / rate);
            } finally {
                muxer.release();
            }
        } catch (RuntimeException | IOException failure) {
            temp.delete();
            throw failure;
        } finally {
            extractor.release();
        }
    }

    interface PcmConsumer {
        void accept(long time, ByteBuffer pcm, int rate, int channels) throws IOException;
    }

    static void decode(MediaExtractor extractor, MediaFormat format, long start, long end,
                       PcmConsumer consumer, IntConsumer progress) throws IOException {
        if (start > 0) extractor.seekTo(Math.max(0, start - 100_000), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        MediaCodec decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
        try {
            decoder.configure(format, null, null, 0);
            decoder.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            long lastActivity = SystemClock.elapsedRealtime();
            int lastProgress = -1;
            while (true) {
                checkCancelled();
                boolean fed = false;
                if (!inputDone) {
                    int input = decoder.dequeueInputBuffer(0);
                    if (input >= 0) {
                        long time = extractor.getSampleTime();
                        if (time < 0 || time >= end) {
                            decoder.queueInputBuffer(input, 0, 0, time < 0 ? 0 : end, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            int size = extractor.readSampleData(decoder.getInputBuffer(input), 0);
                            if (size < 0) throw new IOException("Lectura incompleta de la grabación.");
                            decoder.queueInputBuffer(input, 0, size, time, 0);
                            extractor.advance();
                        }
                        fed = true;
                    }
                }
                int output = decoder.dequeueOutputBuffer(info, fed ? 0 : 1_000);
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat pcm = decoder.getOutputFormat();
                    channels = pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    rate = pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (pcm.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            != AudioFormat.ENCODING_PCM_16BIT) {
                        throw new IOException("El dispositivo no admite este análisis de audio.");
                    }
                } else if (output >= 0) {
                    try {
                        long time = info.presentationTimeUs;
                        if (info.size > 0 && time >= start && time < end) {
                            ByteBuffer pcm = decoder.getOutputBuffer(output);
                            pcm.position(info.offset);
                            pcm.limit(info.offset + info.size);
                            consumer.accept(time, pcm.order(ByteOrder.nativeOrder()), rate, channels);
                            int percent = (int) (100 * (time - start) / (end - start));
                            if (percent != lastProgress) progress.accept(percent);
                            lastProgress = percent;
                        }
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                    } finally {
                        decoder.releaseOutputBuffer(output, false);
                    }
                }
                if (fed || output >= 0) lastActivity = SystemClock.elapsedRealtime();
                if (SystemClock.elapsedRealtime() - lastActivity > 10_000) {
                    throw new IOException("El decodificador dejó de responder.");
                }
            }
        } finally {
            decoder.release();
        }
    }

    private static final class SilenceDetector {
        final long end;
        final List<Gap> gaps;
        final int threshold;
        long quietSince = -1;
        boolean heardAudio;

        SilenceDetector(long end, boolean noisy, List<Gap> gaps) {
            this.end = end;
            this.gaps = gaps;
            // RMS thresholds of about -43 and -35 dBFS for signed 16-bit PCM.
            threshold = noisy ? 583 : 232;
        }

        void accept(long time, ByteBuffer pcm) {
            int samples = pcm.remaining() / Short.BYTES;
            long power = 0;
            while (pcm.remaining() >= Short.BYTES) {
                int value = pcm.getShort();
                power += value * value;
            }
            if (power < (long) threshold * threshold * samples) {
                if (quietSince < 0) quietSince = time;
            } else {
                heardAudio = true;
                endPause(time);
            }
        }

        void endPause(long time) {
            if (quietSince >= 0 && time - quietSince >= MIN_PAUSE_US) {
                gaps.add(new Gap(quietSince + MARGIN_US, time - MARGIN_US));
            }
            quietSince = -1;
        }

        void finish() throws IOException {
            if (!heardAudio) throw new IOException("Todo el tramo suena muy bajo. Prueba sin reducir silencios.");
            endPause(end);
        }
    }

    static void save(android.content.Context context, File file) throws IOException {
        save(context, file, "Edición");
    }

    static void save(android.content.Context context, File file, String prefix) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        Uri uri = RecordingFiles.create(context, prefix);
        boolean saved = false;
        try {
            try (FileInputStream input = new FileInputStream(file);
                 OutputStream output = resolver.openOutputStream(uri, "w")) {
                if (output == null) throw new IOException("No se pudo crear la copia.");
                byte[] buffer = new byte[64 * 1024];
                int length;
                while ((length = input.read(buffer)) >= 0) {
                    checkCancelled();
                    output.write(buffer, 0, length);
                }
            }
            checkCancelled();
            RecordingFiles.publish(resolver, uri);
            saved = true;
        } finally {
            if (!saved) resolver.delete(uri, null, null);
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private AudioEditor() {}
}
