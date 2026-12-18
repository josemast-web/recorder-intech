package com.grabadorinterno.app;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.View;
import android.widget.Toast;

// Android decide qué sensores biométricos compatibles puede ofrecer.
// Tras desbloquear, puedes salir a WhatsApp y volver durante 5 minutos sin repetir la huella.
abstract class ProtectedActivity extends Activity {
    private static final long GRACE_MS = 5 * 60_000;
    private static int visible;
    private static boolean verified;
    private static long leftAt;
    private CancellationSignal prompt;
    private boolean resumed;

    final boolean unlocked() {
        return resumed && verified && !isFinishing() && !isDestroyed()
                && !getSystemService(android.app.KeyguardManager.class).isDeviceLocked();
    }

    protected void onUnlocked() {}

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStart() {
        super.onStart();
        visible++;
        if (verified && visible == 1 && leftAt != 0 && SystemClock.elapsedRealtime() - leftAt > GRACE_MS)
            verified = false;
        cover(!verified);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (unlocked()) onUnlocked();
        if (!verified && prompt == null) {
            cover(true);
            authenticate(() -> {
                verified = true;
                cover(false);
                if (unlocked()) onUnlocked();
            }, this::finishAffinity);
        }
    }

    @Override protected void onStop() {
        if (--visible == 0) leftAt = SystemClock.elapsedRealtime();
        if (prompt != null) {
            prompt.cancel();
            prompt = null;
        }
        super.onStop();
    }

    private void cover(boolean locked) {
        findViewById(android.R.id.content).setVisibility(locked ? View.INVISIBLE : View.VISIBLE);
    }

    private void authenticate(Runnable success, Runnable cancel) {
        if (prompt != null) return;
        BiometricManager biometrics = getSystemService(BiometricManager.class);
        int available = android.os.Build.VERSION.SDK_INT >= 30
                ? biometrics.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                : biometrics.canAuthenticate();
        if (available != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(this, "Configura la biometría en Ajustes de Android para abrir Recorder Intech.",
                    Toast.LENGTH_LONG).show();
            cancel.run();
            return;
        }
        CancellationSignal signal = new CancellationSignal();
        prompt = signal;
        var builder = new BiometricPrompt.Builder(this)
                .setTitle("Recorder Intech").setSubtitle("Usa la biometría del teléfono para entrar.")
                .setConfirmationRequired(false)
                .setNegativeButton("Salir", getMainExecutor(), (d, w) -> {
                    if (prompt != signal) return;
                    prompt = null;
                    cancel.run();
                });
        if (android.os.Build.VERSION.SDK_INT >= 30)
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        try {
            builder.build().authenticate(signal, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    if (prompt != signal || isFinishing() || isDestroyed()) return;
                    prompt = null;
                    success.run();
                }
                @Override public void onAuthenticationError(int code, CharSequence message) {
                    if (prompt != signal || isFinishing() || isDestroyed()) return;
                    prompt = null;
                    cancel.run();
                }
            });
        } catch (RuntimeException error) {
            prompt = null;
            cancel.run();
        }
    }
}
