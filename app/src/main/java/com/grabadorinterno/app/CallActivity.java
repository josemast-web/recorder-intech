package com.grabadorinterno.app;

import android.app.Activity;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;

public final class CallActivity extends ProtectedActivity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView report;
    private TextView played;
    private RadioGroup channels;
    private Button listen;
    private SeekBar position;
    private MediaPlayer player;
    private Thread worker;
    private CallAudio.Result audio;
    private boolean closed;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.call_audio);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            findViewById(android.R.id.content).setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        report = findViewById(R.id.report);
        channels = findViewById(R.id.channels);
        played = findViewById(R.id.played);
        listen = findViewById(R.id.listen);
        position = findViewById(R.id.callPosition);
        findViewById(R.id.leave).setOnClickListener(view -> finish());
        findViewById(R.id.importCall).setOnClickListener(view -> save());
        if (getIntent().getBooleanExtra("separated", false)) {
            String id = getIntent().getData().getLastPathSegment();
            var prefs = getSharedPreferences("clips", 0);
            int signals = prefs.getInt(id + ".signals", -1);
            if (signals >= 0) {
                ready(new CallAudio.Result(null, 2, prefs.getLong(id + ".ms", 0),
                        (signals & 1) != 0, (signals & 2) != 0, false));
                return;
            }
        }
        worker = new Thread(() -> {
            try {
                CallAudio.Result result = CallAudio.analyze(this, getIntent().getData());
                handler.post(() -> ready(result));
            } catch (IOException | RuntimeException failure) {
                Log.w("RecorderIntech", "Could not decode call", failure);
                handler.post(() -> {
                    if (closed) return;
                    findViewById(R.id.busy).setVisibility(View.GONE);
                    report.setText("No se pudo leer el audio. Elige un archivo de audio local, por ejemplo Ogg Opus o M4A.");
                });
            }
        }, "call-analysis");
        worker.start();
    }

    private void ready(CallAudio.Result result) {
        if (closed || isFinishing()) {
            if (result.file() != null) result.file().delete();
            return;
        }
        audio = result;
        worker = null;
        findViewById(R.id.busy).setVisibility(View.GONE);
        findViewById(R.id.review).setVisibility(View.VISIBLE);
        TextView explain = findViewById(R.id.explain);
        if (audio.channels() == 1) {
            channels.setVisibility(View.GONE);
            report.setText("Mono · " + signal(audio.left()));
            explain.setText("Hay un solo canal. Escucha el audio para confirmar si se oyen ambas voces.");
        } else {
            report.setText("Izquierdo · " + signal(audio.left()) + "\nDerecho · " + signal(audio.right()));
            String detail = !audio.left() || !audio.right() ? "Falta señal clara en al menos un canal."
                    : audio.distinct() ? "Hay señal diferente en los dos canales."
                    : "Los canales tienen sonido muy parecido.";
            explain.setText(detail + " Escucha cada lado para confirmar las voces.");
        }
        if (getIntent().getBooleanExtra("separated", false) && audio.channels() == 2) {
            report.setText("WhatsApp · " + signal(audio.left()) + "\nMicrófono · " + signal(audio.right()));
            ((TextView)findViewById(R.id.left)).setText("Solo WhatsApp");
            ((TextView)findViewById(R.id.right)).setText("Solo micrófono");
            explain.setText("Escucha ambas fuentes. Una señal puede ser ruido, música o eco. Comprueba que realmente oyes a los participantes.");
            findViewById(R.id.importCall).setVisibility(View.GONE);
        }
        try {
            player = new MediaPlayer();
            if (audio.file() == null) player.setDataSource(this, getIntent().getData());
            else player.setDataSource(audio.file().getPath());
            player.prepare();
            player.setOnCompletionListener(mp -> {
                pauseAudio();
                mp.seekTo(0);
                position.setProgress(0);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                playbackFailure();
                return true;
            });
            channels.setOnCheckedChangeListener((group, id) -> {
                if (player != null) player.setVolume(id == R.id.right ? 0f : 1f, id == R.id.left ? 0f : 1f);
            });
            listen.setOnClickListener(view -> {
                if (player.isPlaying()) pauseAudio();
                else {
                    player.start();
                    listen.setText("Pausar");
                    tick.run();
                }
            });
            position.setMax(player.getDuration());
            position.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                    if (user && player != null) player.seekTo(value, MediaPlayer.SEEK_CLOSEST);
                    showTime(value);
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) {}
            });
            showTime(0);
        } catch (IOException | RuntimeException failure) {
            playbackFailure();
        }
    }

    private String signal(boolean present) {
        return present ? "Con señal" : "Sin señal suficiente";
    }

    private void showTime(int ms) {
        played.setText(MainActivity.elapsed(ms) + " / " + MainActivity.elapsed(audio.durationMs()));
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player == null) return;
            if (!position.isPressed()) position.setProgress(player.getCurrentPosition());
            handler.postDelayed(this, 250);
        }
    };

    private void pauseAudio() {
        handler.removeCallbacks(tick);
        if (player != null && player.isPlaying()) player.pause();
        listen.setText("Escuchar");
    }

    private void playbackFailure() {
        handler.removeCallbacks(tick);
        if (player != null) player.release();
        player = null;
        listen.setEnabled(false);
        position.setEnabled(false);
        played.setText("No se pudo iniciar la reproducción.");
    }

    private void save() {
        if (worker != null) return;
        pauseAudio();
        findViewById(R.id.review).setVisibility(View.GONE);
        findViewById(R.id.busy).setVisibility(View.VISIBLE);
        worker = new Thread(() -> {
            try {
                AudioEditor.save(this, audio.file(), "Llamada");
                handler.post(() -> {
                    if (closed) return;
                    Toast.makeText(this, "Llamada guardada en Grabaciones.", Toast.LENGTH_SHORT).show();
                    finish();
                });
            } catch (IOException | RuntimeException failure) {
                handler.post(() -> {
                    if (closed) return;
                    worker = null;
                    findViewById(R.id.review).setVisibility(View.VISIBLE);
                    findViewById(R.id.busy).setVisibility(View.GONE);
                    Toast.makeText(this, "No se pudo guardar. Revisa el espacio disponible.", Toast.LENGTH_LONG).show();
                });
            }
        }, "call-save");
        worker.start();
    }

    @Override protected void onStop() {
        pauseAudio();
        super.onStop();
    }

    @Override protected void onDestroy() {
        closed = true;
        handler.removeCallbacks(tick);
        if (worker != null) worker.interrupt();
        if (player != null) player.release();
        if (audio != null && audio.file() != null) audio.file().delete();
        super.onDestroy();
    }
}
