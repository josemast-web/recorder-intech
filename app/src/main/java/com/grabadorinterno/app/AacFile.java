package com.grabadorinterno.app;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class AacFile implements AutoCloseable {
    private final int channels;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final int sampleRate;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private final CaptureStore store;
    private int track = -1;
    private boolean hasSamples;
    private boolean ended;
    private long framesWritten;

    AacFile(ParcelFileDescriptor file, int sampleRate, boolean light) throws IOException {
        this(file, null, sampleRate, light);
    }

    AacFile(CaptureStore store, int sampleRate, boolean light) throws IOException {
        this(null, store, sampleRate, light);
    }

    private AacFile(ParcelFileDescriptor file, CaptureStore store, int sampleRate, boolean light) throws IOException {
        this.sampleRate = sampleRate;
        this.store = store;
        channels = light ? 1 : 2;
        try {
            if (store == null) muxer = new MediaMuxer(file.getFileDescriptor(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaFormat format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE, light ? 48_000 : 128_000);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    void write(short[] stereo, int frames) throws IOException {
        if (channels == 1) {
            // The capture buffer is reused after encoding. Downmix in place.
            for (int i = 0; i < frames; i++) {
                stereo[i] = (short) ((stereo[2 * i] + stereo[2 * i + 1]) / 2);
            }
        }
        int bytesPerFrame = channels * Short.BYTES;
        int frame = 0;
        while (frame < frames) {
            int index = nextInput();
            ByteBuffer buffer = codec.getInputBuffer(index);
            if (buffer == null) throw new IOException("El codificador no entregó su búfer.");
            buffer.clear();
            int chunk = Math.min(buffer.remaining() / bytesPerFrame, frames - frame);
            if (chunk == 0) throw new IOException("El búfer del codificador es demasiado pequeño.");
            buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(stereo, frame * channels, chunk * channels);
            codec.queueInputBuffer(index, 0, chunk * bytesPerFrame, timeUs(), 0);
            framesWritten += chunk;
            frame += chunk;
            drain(0);
        }
    }

    boolean finish() throws IOException {
        if (framesWritten == 0) return false;
        codec.queueInputBuffer(nextInput(), 0, 0, timeUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        while (!ended) {
            if (SystemClock.elapsedRealtime() > deadline) {
                throw new IOException("El codificador no terminó a tiempo.");
            }
            drain(10_000);
        }
        if (!hasSamples) return false;
        if (store == null) muxer.stop();
        else store.finish();
        return true;
    }

    private long timeUs() {
        return framesWritten * 1_000_000L / sampleRate;
    }

    private int nextInput() throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 2_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            int index = codec.dequeueInputBuffer(10_000);
            if (index >= 0) return index;
            drain(0);
        }
        throw new IOException("El codificador de audio no responde.");
    }

    private void drain(long timeoutUs) throws IOException {
        while (!ended) {
            int index = codec.dequeueOutputBuffer(info, timeoutUs);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return;
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (track != -1) throw new IOException("El formato del codificador cambió.");
                if (store == null) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                } else {
                    store.configure(codec.getOutputFormat());
                    track = 0;
                }
            } else if (index >= 0) {
                try {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        ByteBuffer buffer = codec.getOutputBuffer(index);
                        if (buffer == null || track < 0) throw new IOException("No se pudo leer el audio AAC.");
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        if (store == null) muxer.writeSampleData(track, buffer, info);
                        else store.write(buffer, info);
                        hasSamples = true;
                    }
                    ended = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                } finally {
                    codec.releaseOutputBuffer(index, false);
                }
            }
            timeoutUs = 0;
        }
    }

    @Override
    public void close() {
        try {
            if (codec != null) codec.release();
        } finally {
            if (muxer != null) muxer.release();
            if (store != null) store.close();
        }
    }
}
