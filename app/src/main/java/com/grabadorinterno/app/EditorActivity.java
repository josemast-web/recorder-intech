package com.grabadorinterno.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;

public final class EditorActivity extends ProtectedActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private SeekBar startBar, endBar, position;
    private Button startTime, endTime, preview, save;
    private TextView summary;
    private ProgressBar progress;
    private CheckBox shorten, noisy;
    private AudioEditor.Preview prepared;
    private Thread worker;
    private MediaPlayer player;
    private boolean closed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.editor);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            findViewById(android.R.id.content).setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        int duration = getIntent().getIntExtra("duration", 0);
        if (duration <= 0) {
            try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
                metadata.setDataSource(this, getIntent().getData());
                duration = Integer.parseInt(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            } catch (Exception failure) {
                Log.w("GrabadorInterno", "Missing duration", failure);
            }
        }
        if (duration < 100) {
            Toast.makeText(this, "No se pudo leer la duración del audio.", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        TextView name = findViewById(R.id.name);
        name.setText(getIntent().getStringExtra("name"));
        startBar = findViewById(R.id.startBar);
        endBar = findViewById(R.id.endBar);
        startTime = findViewById(R.id.startTime);
        endTime = findViewById(R.id.endTime);
        shorten = findViewById(R.id.shorten);
        noisy = findViewById(R.id.noisy);
        summary = findViewById(R.id.summary);
        preview = findViewById(R.id.preview);
        save = findViewById(R.id.save);
        progress = findViewById(R.id.progress);
        position = findViewById(R.id.position);
        startBar.setMax(duration);
        endBar.setMax(duration);
        endBar.setProgress(duration);
        SeekBar.OnSeekBarChangeListener listener = new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                if (bar == position) {
                    if (player != null) player.seekTo(value, MediaPlayer.SEEK_CLOSEST);
                } else {
                    adjust(bar, value);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        };
        startBar.setOnSeekBarChangeListener(listener);
        endBar.setOnSeekBarChangeListener(listener);
        position.setOnSeekBarChangeListener(listener);
        startTime.setOnClickListener(v -> enterTime(startBar));
        endTime.setOnClickListener(v -> enterTime(endBar));
        shorten.setOnCheckedChangeListener((button, enabled) -> {
            int visibility = enabled ? View.VISIBLE : View.GONE;
            noisy.setVisibility(visibility);
            findViewById(R.id.explanation).setVisibility(visibility);
            changed();
        });
        noisy.setOnCheckedChangeListener((button, enabled) -> changed());
        preview.setOnClickListener(v -> {
            if (player != null) stopPlayback();
            else process(false);
        });
        save.setOnClickListener(v -> process(true));
        findViewById(R.id.cancel).setOnClickListener(v -> finish());
        changed();
    }

    private void adjust(SeekBar bar, int value) {
        if (bar == startBar) startBar.setProgress(Math.min(value, endBar.getProgress() - 100));
        else endBar.setProgress(Math.max(value, startBar.getProgress() + 100));
        changed();
    }

    private void enterTime(SeekBar bar) {
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        field.setText(time(bar.getProgress()));
        field.selectAll();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(bar == startBar ? "Inicio" : "Fin")
                .setMessage("Minutos y segundos (mm:ss) u horas, minutos y segundos (hh:mm:ss).")
                .setView(field).setPositiveButton("Aceptar", null).setNegativeButton("Cancelar", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String[] parts = field.getText().toString().trim().replace(',', '.').split(":", -1);
                if (parts.length > 3) throw new NumberFormatException();
                double total = 0;
                for (int i = 0; i < parts.length; i++) {
                    double number = i == parts.length - 1 ? Double.parseDouble(parts[i]) : Integer.parseInt(parts[i]);
                    if (!Double.isFinite(number) || number < 0 || (i > 0 && number >= 60)) {
                        throw new NumberFormatException();
                    }
                    total = total * 60 + number;
                }
                long ms = Math.round(total * 1000);
                if (ms > bar.getMax() || (bar == startBar && ms > endBar.getProgress() - 100)
                        || (bar == endBar && ms < startBar.getProgress() + 100)) {
                    throw new NumberFormatException();
                }
                adjust(bar, (int) ms);
                dialog.dismiss();
            } catch (NumberFormatException invalid) {
                field.setError("Revisa el tiempo y el orden de los cortes.");
            }
        });
    }

    private static String time(long ms) {
        return MainActivity.elapsed(ms) + String.format(Locale.ROOT, ".%03d", ms % 1000);
    }

    private void changed() {
        clearPreview();
        startTime.setText("Inicio     " + time(startBar.getProgress()));
        endTime.setText("Fin          " + time(endBar.getProgress()));
        summary.setText("Selección   " + time(endBar.getProgress() - startBar.getProgress()));
    }

    private void busy(boolean working) {
        for (View view : new View[]{startBar, endBar, startTime, endTime, shorten, noisy, save, preview}) {
            view.setEnabled(!working);
        }
        progress.setVisibility(working ? View.VISIBLE : View.GONE);
        save.setAlpha(working ? 0.5f : 1);
        if (working) {
            progress.setProgress(0);
            summary.setText("Preparando audio…");
        }
    }

    private void process(boolean saving) {
        if (worker != null) return;
        stopPlayback();
        if (!saving && prepared != null) {
            listen();
            return;
        }
        AudioEditor.Selection selection = new AudioEditor.Selection(startBar.getProgress(),
                endBar.getProgress(), shorten.isChecked(), noisy.isChecked());
        AudioEditor.Preview cached = prepared;
        busy(true);
        worker = new Thread(() -> {
            AudioEditor.Preview result = cached;
            try {
                if (result == null) {
                    result = AudioEditor.prepare(this, getIntent().getData(), selection,
                            percent -> main.post(() -> progress.setProgress(percent)));
                }
                if (saving) AudioEditor.save(this, result.file());
                AudioEditor.Preview ready = result;
                main.post(() -> {
                    if (closed || isFinishing()) {
                        ready.file().delete();
                        return;
                    }
                    worker = null;
                    prepared = ready;
                    busy(false);
                    if (saving) {
                        Toast.makeText(this, "Copia guardada en Grabaciones.", Toast.LENGTH_SHORT).show();
                        finish();
                    } else {
                        summary.setText("Resultado   " + time(ready.durationMs()) + "   ·   Antes   "
                                + time(selection.endMs() - selection.startMs()));
                        if (hasWindowFocus()) listen();
                    }
                });
            } catch (IOException | RuntimeException error) {
                if (result != null && cached == null) result.file().delete();
                Log.w("GrabadorInterno", "Edit failed", error);
                main.post(() -> {
                    if (closed) return;
                    worker = null;
                    busy(false);
                    summary.setText(error instanceof IOException && error.getMessage() != null
                            ? error.getMessage() : "No se pudo editar el audio. Revisa el espacio disponible.");
                });
            }
        }, "audio-edit");
        worker.start();
    }

    private void listen() {
        player = new MediaPlayer();
        try {
            player.setDataSource(prepared.file().getPath());
            player.setOnCompletionListener(mp -> stopPlayback());
            player.setOnErrorListener((mp, what, extra) -> {
                stopPlayback();
                summary.setText("No se pudo reproducir la vista previa.");
                return true;
            });
            player.prepare();
            position.setMax(player.getDuration());
            position.setVisibility(View.VISIBLE);
            preview.setText("Detener vista previa");
            player.start();
            updatePosition.run();
        } catch (IOException | RuntimeException failure) {
            stopPlayback();
            summary.setText("No se pudo abrir la vista previa.");
        }
    }

    private final Runnable updatePosition = new Runnable() {
        @Override public void run() {
            if (player == null) return;
            if (!position.isPressed()) position.setProgress(player.getCurrentPosition());
            main.postDelayed(this, 250);
        }
    };

    private void stopPlayback() {
        if (player == null) return;
        main.removeCallbacks(updatePosition);
        player.release();
        player = null;
        preview.setText("Escuchar vista previa");
        position.setVisibility(View.GONE);
    }

    private void clearPreview() {
        stopPlayback();
        if (prepared != null) prepared.file().delete();
        prepared = null;
    }

    @Override protected void onStop() {
        stopPlayback();
        super.onStop();
    }

    @Override protected void onDestroy() {
        closed = true;
        if (worker != null) worker.interrupt();
        clearPreview();
        super.onDestroy();
    }
}
