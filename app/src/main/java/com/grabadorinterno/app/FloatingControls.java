package com.grabadorinterno.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

final class FloatingControls implements AutoCloseable {
    private static final String PREFS = "controls";
    private static final String ENABLED = "floating";
    private static final int AQUA = 0xff72e7cd;
    private static final int AMBER = 0xffffcf80;
    private final Context context;
    private final WindowManager windows;
    private final WindowManager.LayoutParams layout;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout panel;
    private final LinearLayout actions;
    private final TextView timer;
    private final TextView signal;
    private final ImageButton pause;
    private final ImageButton microphone;
    private int revision = -1;
    private boolean attached;

    static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ENABLED, enabled).apply();
    }

    FloatingControls(RecordingService service) {
        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.Display screen = service.getSystemService(android.hardware.display.DisplayManager.class)
                    .getDisplay(android.view.Display.DEFAULT_DISPLAY);
            context = service.createDisplayContext(screen).createWindowContext(type, null);
        } else {
            context = service;
        }
        windows = context.getSystemService(WindowManager.class);
        layout = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        layout.setTitle("Recorder Intech");
        layout.gravity = Gravity.TOP | Gravity.START;
        layout.x = dp(12);
        layout.y = dp(82);

        panel = new LinearLayout(context);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(6), dp(3), dp(6), dp(3));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xf5101721);
        background.setCornerRadius(dp(24));
        background.setStroke(dp(1), 0xff43596b);
        panel.setBackground(background);
        panel.setElevation(dp(5));

        actions = new LinearLayout(context);
        LinearLayout handle = new LinearLayout(context);
        handle.setOrientation(LinearLayout.VERTICAL);
        handle.setGravity(Gravity.CENTER);
        handle.setMinimumWidth(dp(88));
        handle.setMinimumHeight(dp(48));
        timer = label(16);
        signal = label(11);
        handle.addView(timer);
        handle.addView(signal);
        handle.setContentDescription("Mover o contraer controles");
        handle.setOnClickListener(v -> {
            boolean expand = actions.getVisibility() != View.VISIBLE;
            actions.setVisibility(expand ? View.VISIBLE : View.GONE);
            handle.setContentDescription(expand ? "Mover o contraer controles" : "Mover o ampliar controles");
            panel.post(this::reposition);
        });
        handle.setOnTouchListener(new Drag());
        panel.addView(handle);
        panel.addView(actions);
        pause = control(RecordingService.TOGGLE_PAUSE, AQUA);
        microphone = control(RecordingService.TOGGLE_MIC, AQUA);
        ImageButton stop = control(RecordingService.STOP, 0xffffadac);
        stop.setImageResource(R.drawable.ic_stop);
        stop.setContentDescription("Detener y guardar");
    }

    private TextView label(int size) {
        TextView view = new TextView(context);
        view.setGravity(Gravity.CENTER);
        view.setTextSize(size);
        view.setTextColor(0xfff2f6f9);
        view.setFontFeatureSettings("tnum");
        return view;
    }

    private ImageButton control(String action, int color) {
        ImageButton button = new ImageButton(context);
        button.setColorFilter(color);
        button.setBackgroundResource(android.R.drawable.list_selector_background);
        button.setOnClickListener(view -> context.startService(
                new Intent(context, RecordingService.class).setAction(action)));
        actions.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return button;
    }

    void show() {
        windows.addView(panel, layout);
        attached = true;
        tick.run();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!attached) return;
            RecordingService.Status status = RecordingService.status;
            boolean paused = status.phase() == RecordingService.Phase.PAUSED;
            boolean active = RecordingService.internalSignal();
            if (revision != status.revision()) {
                revision = status.revision();
                pause.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
                pause.setContentDescription(paused ? "Reanudar" : "Pausar");
                boolean mic = status.microphone() != 0;
                microphone.setImageResource(mic ? R.drawable.ic_mic : R.drawable.ic_mic_off);
                microphone.setContentDescription(mic ? "Apagar micrófono" : "Activar micrófono");
            }
            String time = MainActivity.elapsed(RecordingService.recordedMs);
            if (!time.contentEquals(timer.getText())) timer.setText(time);
            String state = active ? "Con audio" : "Sin señal";
            if (RecordingService.callMode) state = active ? "WhatsApp" : "WhatsApp · Sin señal";
            else state = active ? "Reunión" : "Reunión · Sin señal";
            if (paused) state = "En pausa";
            if (!state.contentEquals(signal.getText())) {
                signal.setText(state);
                signal.setTextColor(paused || !active ? AMBER : AQUA);
            }
            handler.postDelayed(this, 250);
        }
    };

    private int dp(int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    private void reposition() {
        if (!attached) return;
        DisplayMetrics screen = context.getResources().getDisplayMetrics();
        layout.x = Math.max(0, Math.min(layout.x, screen.widthPixels - panel.getWidth()));
        layout.y = Math.max(0, Math.min(layout.y, screen.heightPixels - panel.getHeight()));
        try {
            windows.updateViewLayout(panel, layout);
        } catch (RuntimeException failure) {
            Log.w("RecorderIntech", "Overlay update failed", failure);
            close();
        }
    }

    private final class Drag implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(context).getScaledTouchSlop();
        private int originX, originY;
        private float downX, downY;
        private boolean moving;

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    originX = layout.x;
                    originY = layout.y;
                    downX = event.getRawX();
                    downY = event.getRawY();
                    moving = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    int dx = Math.round(event.getRawX() - downX);
                    int dy = Math.round(event.getRawY() - downY);
                    if (Math.abs(dx) > slop || Math.abs(dy) > slop) moving = true;
                    if (moving) {
                        layout.x = originX + dx;
                        layout.y = originY + dy;
                        reposition();
                    }
                }
                case MotionEvent.ACTION_UP -> {
                    if (!moving) view.performClick();
                }
                default -> { }
            }
            return true;
        }
    }

    @Override public void close() {
        handler.removeCallbacks(tick);
        if (!attached) return;
        attached = false;
        try {
            windows.removeViewImmediate(panel);
        } catch (IllegalArgumentException removed) {
            Log.d("RecorderIntech", "Overlay already removed");
        }
    }
}
