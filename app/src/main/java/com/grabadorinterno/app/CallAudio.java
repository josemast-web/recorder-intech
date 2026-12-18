package com.grabadorinterno.app;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

final class CallAudio implements AudioEditor.PcmConsumer {
    private final short[] samples = new short[4096];
    private final ParcelFileDescriptor output;
    private AacFile encoder;
    private int rate;
    private int channels;
    private long frames;
    private long leftActive;
    private long rightActive;
    private long different;

    record Result(File file, int channels, long durationMs, boolean left, boolean right, boolean distinct) {}

    private CallAudio(ParcelFileDescriptor output) {
        this.output = output;
    }

    static Result analyze(Context context, Uri source) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        File file = File.createTempFile("llamada-", ".m4a", context.getCacheDir());
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)) {
            extractor.setDataSource(context, source, null);
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                if (!format.getString(MediaFormat.KEY_MIME).startsWith("audio/")) continue;
                extractor.selectTrack(i);
                CallAudio capture = new CallAudio(descriptor);
                try {
                    // Ogg files may have no duration or a rounded duration. Read to end of stream.
                    AudioEditor.decode(extractor, format, 0, Long.MAX_VALUE, capture,
                            ignored -> {});
                    if (capture.encoder == null || !capture.encoder.finish()) {
                        throw new IOException("El archivo no contiene muestras de audio.");
                    }
                    return capture.result(file);
                } finally {
                    if (capture.encoder != null) capture.encoder.close();
                }
            }
            throw new IOException("El archivo no contiene una pista de audio compatible.");
        } catch (IOException | RuntimeException failure) {
            file.delete();
            throw failure;
        } finally {
            extractor.release();
        }
    }

    @Override public void accept(long time, ByteBuffer pcm, int sampleRate, int count) throws IOException {
        if (encoder == null) {
            if (count < 1 || count > 2 || sampleRate < 8000 || sampleRate > 48000) {
                throw new IOException("Se admite audio mono o estéreo de 8 a 48 kHz.");
            }
            rate = sampleRate;
            channels = count;
            encoder = new AacFile(output, rate, channels == 1);
        }
        if (sampleRate != rate || channels != count) throw new IOException("Cambió el formato del audio.");
        while (pcm.remaining() >= channels * 2) {
            int length = Math.min(samples.length / 2, pcm.remaining() / (2 * channels));
            for (int i = 0; i < length; i++) {
                short left = pcm.getShort();
                short right = channels == 1 ? left : pcm.getShort();
                samples[i * 2] = left;
                samples[i * 2 + 1] = right;
                if (Math.abs(left) > 160) leftActive++;
                if (Math.abs(right) > 160) rightActive++;
                if (Math.abs(left - right) > 160) different++;
            }
            frames += length;
            encoder.write(samples, length);
        }
    }

    private Result result(File file) {
        long minimum = Math.min(rate / 20, frames / 10);
        return new Result(file, channels, frames * 1000 / rate, leftActive > minimum,
                rightActive > minimum, different > minimum);
    }
}
