package com.grabadorinterno.app;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.muntashirakon.adb.LocalActivation;

/**
 * Activa el módulo de WhatsApp sin pasos manuales, después de la vinculación inicial:
 * 1. Enciende la depuración inalámbrica (si la app ya recibió WRITE_SECURE_SETTINGS en una activación anterior).
 * 2. Prueba el último puerto que funcionó y, si cambió, lo busca en 127.0.0.1.
 * 3. Arranca el módulo y guarda el puerto para la próxima vez.
 * Todo ocurre dentro del propio teléfono; no se conecta a otros equipos ni a Internet.
 */
final class AutoActivation {
    private static final AtomicBoolean running = new AtomicBoolean();
    static volatile String progress = "";

    private AutoActivation() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("local_access", Context.MODE_PRIVATE);
    }

    static boolean linked(Context c) {
        try { return LocalActivation.hasKey() && prefs(c).getBoolean("linked", false); }
        catch (Exception e) { return false; }
    }

    static boolean busy() { return running.get(); }

    /** Lanza la activación en segundo plano. {@code done} recibe true si el módulo quedó listo. */
    static void start(Context context, java.util.function.Consumer<Boolean> done) {
        Context app = context.getApplicationContext();
        if (CallAccess.ready()) { if (done != null) done.accept(true); return; }
        if (!linked(app) || running.getAndSet(true)) { if (done != null) done.accept(false); return; }
        new Thread(() -> {
            boolean ok = false;
            try { ok = activate(app); }
            catch (RuntimeException ignored) {}
            finally {
                running.set(false);
                progress = ok ? "" : progress;
                if (done != null) done.accept(ok);
            }
        }, "AutoActivation").start();
    }

    private static boolean activate(Context app) {
        boolean enabledNow = enableWirelessDebugging(app);
        int saved = prefs(app).getInt("port", 0);
        List<Integer> tried = new ArrayList<>();
        // Si acabamos de encender la depuración, Android tarda unos segundos en abrir el puerto.
        long deadline = SystemClock.elapsedRealtime() + (enabledNow ? 12_000 : 0);
        do {
            if (saved != 0 && !tried.contains(saved)) {
                progress = "Activando WhatsApp…";
                if (LocalActivation.probe(saved)) {
                    tried.add(saved);
                    if (tryPort(app, saved)) return true;
                }
            }
            progress = "Buscando la depuración inalámbrica…";
            for (int port : LocalActivation.scanLocal()) {
                if (tried.contains(port)) continue;
                tried.add(port);
                progress = "Activando WhatsApp…";
                if (tryPort(app, port)) return true;
            }
            if (SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(1500);
        } while (SystemClock.elapsedRealtime() < deadline);
        progress = wirelessDebuggingOn(app)
                ? "No se pudo activar WhatsApp. Si Android olvidó el vínculo, vuelve a vincular en Configurar."
                : "Enciende Depuración inalámbrica (conectado a Wi-Fi) y vuelve a intentarlo.";
        return false;
    }

    private static boolean tryPort(Context app, int port) {
        try {
            LocalActivation.activate(app, port);
        } catch (Exception e) {
            return false;
        }
        for (int i = 0; i < 40 && !CallAccess.ready(); i++) SystemClock.sleep(120);
        if (!CallAccess.ready()) return false;
        prefs(app).edit().putInt("port", port).apply();
        return true;
    }

    static boolean canToggle(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean wirelessDebuggingOn(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), "adb_wifi_enabled", 0) == 1;
    }

    /** Devuelve true si la encendió en este momento. */
    private static boolean enableWirelessDebugging(Context c) {
        if (wirelessDebuggingOn(c) || !canToggle(c)) return false;
        try {
            Settings.Global.putInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
            Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 1);
            progress = "Encendiendo la depuración inalámbrica…";
            return Settings.Global.putInt(c.getContentResolver(), "adb_wifi_enabled", 1);
        } catch (RuntimeException denied) {
            return false;
        }
    }
}
