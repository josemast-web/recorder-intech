package com.grabadorinterno.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.concurrent.TimeoutException;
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

    /** Puerto cero indica búsqueda local. Ambos modos esperan la misma confirmación. */
    static void start(Context context, int port, java.util.function.Consumer<Boolean> done) {
        Context app = context.getApplicationContext();
        if (CallAccess.ready()) { done.accept(true); return; }
        if (!linked(app)) { progress = "Vincula este teléfono primero."; done.accept(false); return; }
        if (running.getAndSet(true)) return;
        progress = "Comprobando el vínculo local…";
        new Thread(() -> {
            boolean ok = false;
            try {
                ok = activate(app, port);
                if (!ok) progress = "Revisa la depuración inalámbrica, el puerto de conexión y el vínculo de este teléfono.";
            } catch (TimeoutException e) {
                progress = "El teléfono aceptó la conexión, pero el módulo no confirmó el inicio. Pulsa Activar para reintentar.";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                progress = "Se interrumpió la activación. Vuelve a intentarlo.";
            } catch (RuntimeException e) {
                progress = "No se pudo iniciar el módulo. Vuelve a intentarlo.";
            }
            finally {
                if (ok) progress = "";
                running.set(false);
                done.accept(ok);
            }
        }, "AutoActivation").start();
    }

    private static boolean activate(Context app, int port) throws TimeoutException, InterruptedException {
        if (port != 0) return tryPort(app, port);
        int saved = prefs(app).getInt("port", 0);
        if (saved != 0 && LocalActivation.probe(saved) && tryPort(app, saved)) return true;
        progress = "Buscando la depuración inalámbrica…";
        for (int candidate : LocalActivation.scanLocal()) {
            if (candidate != saved && tryPort(app, candidate)) return true;
        }
        return false;
    }

    private static boolean tryPort(Context app, int port) throws TimeoutException, InterruptedException {
        progress = "Esperando la confirmación del módulo…";
        try {
            LocalActivation.activate(app, port, CallAccess::ready);
        } catch (TimeoutException | InterruptedException e) {
            throw e;
        } catch (Exception e) {
            return false;
        }
        if (!CallAccess.ready()) throw new TimeoutException();
        prefs(app).edit().putInt("port", port).apply();
        return true;
    }
}
