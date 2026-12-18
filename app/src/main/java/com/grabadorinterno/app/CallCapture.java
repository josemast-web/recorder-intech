package com.grabadorinterno.app;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongConsumer;

final class CallCapture {
    static PcmCapture.Result run(Context context, boolean test, BooleanSupplier stopping,
                                 BooleanSupplier paused, IntSupplier mic, Runnable started,
                                 PcmCapture.Levels levels, LongConsumer elapsed) {
        Uri uri = null;
        boolean saved = false;
        String issue = null;
        long total = 0, remoteSamples = 0, localSamples = 0;
        byte[] pcm = new byte[3840];
        short[] stereo = new short[1920];
        var input = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        try {
            uri = RecordingFiles.create(context, test ? "Prueba WhatsApp" : "WhatsApp");
            try (AacFile file = new AacFile(new CaptureStore(context, uri), 48000, false)) {
                long last = SystemClock.elapsedRealtime();
                CaptureClock clock = new CaptureClock(last);
                boolean suspended = false;
                started.run();
                while (!stopping.getAsBoolean()) {
                    boolean pause = paused.getAsBoolean();
                    clock.tick(SystemClock.elapsedRealtime(), pause);
                    if (clock.expired(test)) {
                        if (total == 0) issue = "Prueba sin datos de llamada tras 10 s. Comprueba WhatsApp.";
                        break;
                    }
                    if (pause) {
                        if (!suspended) CallAccess.close(CallAccess.PAUSE);
                        suspended = true;
                        last = SystemClock.elapsedRealtime();
                        SystemClock.sleep(45);
                        continue;
                    }
                    suspended = false;
                    int frames;
                    try { frames = CallAccess.read(CallAccess.READ, mic.getAsInt() != 0, pcm); }
                    catch (IOException disconnected) { issue = disconnected.getMessage(); break; }
                    long now = SystemClock.elapsedRealtime();
                    if (frames == -2) { issue = "La llamada de WhatsApp dejó de estar activa."; break; }
                    if (frames == -3) { issue = "Android rechazó la captura exclusiva de WhatsApp."; break; }
                    if (frames <= 0) {
                        if (now - last > (frames == -1 ? 300_000 : 5000)) {
                            issue = frames == -1 ? "No se detectó una llamada activa de WhatsApp en 5 min."
                                    : "WhatsApp no proporcionó audio. Comprueba los permisos.";
                            break;
                        }
                        SystemClock.sleep(frames == -1 ? 200 : 5);
                        continue;
                    }
                    last = now;
                    if (paused.getAsBoolean() || stopping.getAsBoolean()) continue;
                    if (test) frames = (int)Math.min(frames, 480000 - total);
                    input.rewind();
                    input.get(stereo, 0, frames * 2);
                    int remote = 0, local = 0;
                    for (int i = 0; i < frames * 2; i += 2) {
                        if (Math.abs(stereo[i]) > 160) remoteSamples++;
                        if (Math.abs(stereo[i+1]) > 160) localSamples++;
                        remote = Math.max(remote, Math.abs(stereo[i]));
                        local = Math.max(local, Math.abs(stereo[i+1]));
                    }
                    levels.update(remote, local, now);
                    file.write(stereo, frames);
                    total += frames;
                    elapsed.accept(total / 48);
                    if (test && total >= 480000) break;
                }
                if (!file.finish()) return new PcmCapture.Result(false, issue);
            }
            CaptureStore.publish(context, uri);
            saved = true;
            context.getSharedPreferences("clips", 0).edit()
                    .putInt(uri.getLastPathSegment()+".signals", (remoteSamples > 2400 ? 1 : 0)
                            | (localSamples > 2400 ? 2 : 0)).apply();
        } catch (IOException | RuntimeException failure) {
            issue = "No se pudo guardar la llamada. Se conservarán los tramos disponibles para intentar recuperarlos.";
        } finally {
            // Solo cierra la captura: el modulo queda listo para la siguiente llamada.
            CallAccess.close(CallAccess.END);
            if (!saved && uri != null) {
                CaptureStore.interrupted(context, uri, false);
            }
        }
        return new PcmCapture.Result(saved, issue);
    }
}
