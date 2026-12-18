package com.grabadorinterno.app;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.LongConsumer;

/** Grabación de reuniones presenciales: solo micrófono, sin permiso de captura de pantalla. */
final class PcmCapture {
    private static final int SAMPLE_RATE = 48_000;
    private static final int BLOCK_FRAMES = SAMPLE_RATE / 50;
    private static final String TAG = "GrabadorInterno";
    /** Identificador de micrófono que significa «automático» (micrófono del celular). */
    static final int AUTOMATIC = -1;

    record Result(boolean saved, String problem) {}

    interface Levels {
        void update(int systemPeak, int micPeak, long time);
    }

    static AudioFormat format(int rate, int mask) {
        return new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(mask).build();
    }

    static int bufferBytes(int rate, int mask) {
        int minimum = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IllegalStateException("Formato de captura incompatible.");
        return Math.max(minimum * 2, BLOCK_FRAMES * (mask == AudioFormat.CHANNEL_IN_MONO ? 2 : 4) * 4);
    }

    record Options(boolean shortenPauses, boolean test) {}

    static int resolve(Context context, int requested) {
        if (requested != AUTOMATIC) return requested;
        var devices = Microphone.available(context.getSystemService(AudioManager.class));
        for (AudioDeviceInfo device : devices)
            if (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) return device.getId();
        return devices.isEmpty() ? 0 : devices.get(0).getId();
    }

    static Result run(Context context, Options options, BooleanSupplier stopping,
                      BooleanSupplier paused, IntSupplier microphoneId, Runnable started,
                      IntConsumer microphoneFailed, Levels levels, LongConsumer elapsed) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        Uri destination = null;
        boolean saved = false;
        String problem = null;
        Microphone microphone = null;
        try {
            if (stopping.getAsBoolean()) return new Result(false, null);
            String prefix = options.test() ? "Prueba" : "Reunión";
            destination = RecordingFiles.create(context, prefix);
            try (ParcelFileDescriptor file = context.getContentResolver().openFileDescriptor(destination, "rw")) {
                if (file == null) throw new IOException("No se pudo abrir el archivo.");
                try (AacFile encoder = new AacFile(file, SAMPLE_RATE, true)) {
                    MeetingAudio meeting = new MeetingAudio(encoder, options.shortenPauses());
                    if (!stopping.getAsBoolean()) started.run();
                    short[] stereo = new short[BLOCK_FRAMES * 2];
                    short[] mono = new short[BLOCK_FRAMES];
                    long totalFrames = 0;
                    long lastTick = SystemClock.elapsedRealtime();
                    long retryAt = 0;
                    int currentDevice = 0;
                    while (!stopping.getAsBoolean()) {
                        long now = SystemClock.elapsedRealtime();
                        boolean pause = paused.getAsBoolean();
                        int requestedDevice = pause ? 0 : microphoneId.getAsInt();
                        if (requestedDevice != currentDevice || (microphone == null && requestedDevice != 0 && now >= retryAt)) {
                            if (microphone != null) microphone.close();
                            microphone = null;
                            currentDevice = requestedDevice;
                            int id = resolve(context, requestedDevice);
                            if (id > 0) {
                                try {
                                    microphone = new Microphone(context, id, SAMPLE_RATE);
                                } catch (RuntimeException failure) {
                                    Log.w(TAG, "Microphone could not start", failure);
                                    if (requestedDevice != AUTOMATIC) microphoneFailed.accept(requestedDevice);
                                    retryAt = now + 3_000;
                                }
                            } else retryAt = now + 3_000;
                        }
                        if (pause) {
                            lastTick = now;
                            SystemClock.sleep(20);
                            continue;
                        }
                        int frames;
                        int peak = 0;
                        if (microphone != null) {
                            try {
                                frames = microphone.read(mono, BLOCK_FRAMES);
                            } catch (RuntimeException failure) {
                                Log.w(TAG, "Microphone routing was interrupted", failure);
                                microphone.close();
                                microphone = null;
                                if (requestedDevice != AUTOMATIC) microphoneFailed.accept(requestedDevice);
                                retryAt = now + 3_000;
                                continue;
                            }
                            if (frames <= 0) {
                                // Mantiene el tiempo real aunque el micrófono aún no entregue audio.
                                if (now - lastTick < 250) { SystemClock.sleep(5); continue; }
                                frames = (int) Math.min(BLOCK_FRAMES, (now - lastTick) * SAMPLE_RATE / 1000);
                                java.util.Arrays.fill(mono, 0, frames, (short) 0);
                            }
                        } else {
                            // Micrófono apagado: se escribe silencio para conservar la línea de tiempo.
                            if (now - lastTick < 20) { SystemClock.sleep(5); continue; }
                            frames = (int) Math.min(BLOCK_FRAMES, (now - lastTick) * SAMPLE_RATE / 1000);
                            java.util.Arrays.fill(mono, 0, frames, (short) 0);
                        }
                        lastTick = now;
                        if (paused.getAsBoolean() || stopping.getAsBoolean()) continue;
                        if (options.test()) frames = (int) Math.min(frames, SAMPLE_RATE * 10L - totalFrames);
                        for (int i = 0; i < frames; i++) {
                            short sample = mono[i];
                            peak = Math.max(peak, Math.abs(sample));
                            stereo[2 * i] = stereo[2 * i + 1] = sample;
                        }
                        levels.update(peak, peak, now);
                        meeting.write(stereo, frames);
                        totalFrames += frames;
                        elapsed.accept(totalFrames * 1_000L / SAMPLE_RATE);
                        if (options.test() && totalFrames >= SAMPLE_RATE * 10L) break;
                    }
                    meeting.finish();
                    saved = encoder.finish();
                }
            }
            if (saved) {
                saved = false;
                RecordingFiles.publish(context.getContentResolver(), destination);
                saved = true;
            }
        } catch (IOException | RuntimeException failure) {
            saved = false;
            problem = "No se pudo guardar la grabación. Revisa los permisos y el espacio disponible.";
            Log.e(TAG, "Recording failed", failure);
        } finally {
            if (microphone != null) microphone.close();
            if (destination != null && !saved) {
                try {
                    context.getContentResolver().delete(destination, null, null);
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Could not remove unfinished audio", failure);
                }
            }
        }
        return new Result(saved, problem);
    }

    private PcmCapture() {}
}
