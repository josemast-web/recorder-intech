package com.grabadorinterno.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.concurrent.atomic.AtomicBoolean;

import io.github.muntashirakon.adb.LocalActivation;

/** Solo se ejecuta tras una petición explícita en Gestionar acceso. */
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
        int saved = prefs(app).getInt("port", 0);
        progress = "Comprobando el vínculo local…";
        if (saved != 0 && LocalActivation.probe(saved) && tryPort(app, saved)) return true;
        progress = "Buscando la depuración inalámbrica…";
        for (int port : LocalActivation.scanLocal()) {
            if (port != saved && tryPort(app, port)) return true;
        }
        progress = "Comprueba la depuración inalámbrica en Ajustes y el vínculo de este teléfono.";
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
}
