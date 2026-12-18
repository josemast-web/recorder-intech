package com.grabadorinterno.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.widget.RemoteViews;

public final class RecordingService extends Service {
    static final String START = "com.grabadorinterno.app.START";
    static final String STOP = "com.grabadorinterno.app.STOP";
    static final String TOGGLE_PAUSE = "com.grabadorinterno.app.TOGGLE_PAUSE";
    static final String TOGGLE_MIC = "com.grabadorinterno.app.TOGGLE_MIC";
    static final String SET_MIC = "com.grabadorinterno.app.SET_MIC";
    static final String REFRESH_OVERLAY = "com.grabadorinterno.app.REFRESH_OVERLAY";
    static final String MICROPHONE = "microphone";
    static final String SHORTEN = "shorten";
    static final String MEETING = "meeting";
    static final String CALL = "whatsapp";
    static volatile boolean callMode;
    static final String TEST = "test";
    static volatile boolean meetingMode;
    static volatile boolean testing;
    private static volatile boolean heardMic;
    private static volatile boolean micRequested;
    static volatile boolean lightMode;
    private static final String CHANNEL = "recording";
    private static final int NOTIFICATION_ID = 190;

    enum Phase { IDLE, STARTING, RECORDING, PAUSED, SAVING }
    record Status(Phase phase, String message, int microphone, int revision) {}
    static volatile Status status = new Status(Phase.IDLE, "", 0, 0);
    static volatile int systemPeak;
    static volatile int micPeak;
    static volatile long recordedMs;
    static volatile boolean overlayUnavailable;
    private static volatile long lastSignal;
    private static volatile boolean receivedAudio;
    static volatile boolean communicationMode;
    private final Runnable checkMode = new Runnable() {
        @Override public void run() {
            if (!isCapturing()) return;
            int mode = getSystemService(AudioManager.class).getMode();
            communicationMode = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                    || (Build.VERSION.SDK_INT >= 33 && (mode == AudioManager.MODE_CALL_REDIRECT
                    || mode == AudioManager.MODE_COMMUNICATION_REDIRECT));
            main.postDelayed(this, 1000);
        }
    };
    private FloatingControls overlay;

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean stopRequested;
    private boolean active;
    private int preferredMicrophone;
    private PowerManager.WakeLock wakeLock;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (!START.equals(action)) {
            if (!active) {
                stopSelf();
            } else if (STOP.equals(action)) {
                requestStop();
            } else if (isCapturing()) {
                if (TOGGLE_PAUSE.equals(action)) togglePause();
                if (TOGGLE_MIC.equals(action)) toggleMicrophone();
                if (SET_MIC.equals(action)) setMicrophone(intent.getIntExtra(MICROPHONE, 0));
                if (REFRESH_OVERLAY.equals(action)) refreshOverlay();
            }
            return START_NOT_STICKY;
        }
        if (active) return START_NOT_STICKY;
        stopRequested = false;
        systemPeak = 0;
        micPeak = 0;
        recordedMs = 0;
        lastSignal = 0;
        receivedAudio = false;
        heardMic = false;
        overlayUnavailable = false;
        active = true;
        preferredMicrophone = intent.getIntExtra(MICROPHONE, 0);
        micRequested = preferredMicrophone != 0;
        callMode = intent.getBooleanExtra(CALL, false);
        meetingMode = !callMode;
        testing = intent.getBooleanExtra(TEST, false);
        lightMode = meetingMode;
        PcmCapture.Options options = new PcmCapture.Options(intent.getBooleanExtra(SHORTEN, false), testing);
        setStatus(Phase.STARTING, "", preferredMicrophone);
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "Grabación en curso", NotificationManager.IMPORTANCE_LOW));
            int type = Build.VERSION.SDK_INT >= 30 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0;
            startForeground(NOTIFICATION_ID, notification(), type);
            wakeLock = getSystemService(PowerManager.class).newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, getPackageName() + ":audio-capture");
            wakeLock.acquire();
            if (callMode) {
                if (!CallAccess.ready()) throw new IllegalStateException("Activa el módulo de WhatsApp");
                new Thread(() -> {
                    var result = CallCapture.run(this, testing, () -> stopRequested,
                            () -> status.phase() == Phase.PAUSED, () -> status.microphone(),
                            () -> main.post(this::recordingStarted), RecordingService::reportLevels,
                            millis -> recordedMs = millis);
                    main.post(() -> complete(result));
                }, "whatsapp").start();
                return START_NOT_STICKY;
            }
            new Thread(() -> {
                PcmCapture.Result result = PcmCapture.run(this, options, () -> stopRequested,
                        () -> status.phase() == Phase.PAUSED, () -> status.microphone(),
                        () -> main.post(this::recordingStarted), (id, available) -> main.post(() -> microphoneChanged(id, available)),
                        RecordingService::reportLevels, millis -> recordedMs = millis);
                main.post(() -> complete(result));
            }, "audio-capture").start();
        } catch (RuntimeException failure) {
            Log.e("GrabadorInterno", "Could not start capture service", failure);
            complete(new PcmCapture.Result(false, "No se pudo iniciar la grabación."));
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        boolean paused = status.phase() == Phase.PAUSED;
        boolean microphone = status.microphone() != 0;
        String subtitle = switch (status.phase()) {
            case PAUSED -> "En pausa";
            case RECORDING -> callMode ? (microphone ? "WhatsApp y micrófono" : "Solo WhatsApp") : microphone ? "Reunión · grabando" : "Reunión · micrófono silenciado";
            case SAVING -> "Guardando";
            default -> "Iniciando captura";
        };
        if (!paused && RETRY.equals(status.message())) subtitle = RETRY;
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setContentTitle(callMode ? "Recorder Intech · WhatsApp" : getString(R.string.app_name))
                .setContentText(subtitle)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (isCapturing()) {
            RemoteViews controls = new RemoteViews(getPackageName(), R.layout.notification_controls);
            controls.setTextViewText(R.id.notification_status, paused ? "En pausa" : RETRY.equals(status.message()) ? "Sin micrófono" : testing ? "Prueba" : "Grabando");
            bindControl(controls, R.id.notification_pause, paused ? R.drawable.ic_play : R.drawable.ic_pause,
                    paused ? "Reanudar" : "Pausar", TOGGLE_PAUSE, 1);
            bindControl(controls, R.id.notification_stop, R.drawable.ic_stop, "Detener y guardar", STOP, 2);
            bindControl(controls, R.id.notification_mic, microphone ? R.drawable.ic_mic : R.drawable.ic_mic_off,
                    microphone ? "Apagar micrófono" : "Activar micrófono", TOGGLE_MIC, 3);
            builder.setStyle(new Notification.DecoratedCustomViewStyle())
                    .setCustomContentView(controls)
                    .setCustomBigContentView(controls);
        } else if (status.phase() == Phase.STARTING) {
            builder.addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop),
                    "Detener", controlIntent(STOP, 2)).build());
        }
        return builder.build();
    }

    private void bindControl(RemoteViews views, int id, int icon, String description, String action, int request) {
        views.setImageViewResource(id, icon);
        views.setContentDescription(id, description);
        views.setOnClickPendingIntent(id, controlIntent(action, request));
    }

    private PendingIntent controlIntent(String action, int request) {
        return PendingIntent.getService(this, request,
                new Intent(this, RecordingService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
    }

    private boolean isCapturing() {
        return status.phase() == Phase.RECORDING || status.phase() == Phase.PAUSED;
    }

    private void updateNotification() {
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification());
    }

    private void recordingStarted() {
        if (!stopRequested) {
            setStatus(Phase.RECORDING, status.message(), status.microphone());
            checkMode.run();
            updateNotification();
            refreshOverlay();
        }
    }

    private static void reportLevels(int system, int mic, long time) {
        systemPeak = system;
        micPeak = mic;
        if (mic > 100) heardMic = true;
        if (system > 32) {
            lastSignal = time;
            receivedAudio = true;
        }
    }

    static boolean internalSignal() {
        return lastSignal != 0 && SystemClock.elapsedRealtime() - lastSignal < 1500;
    }

    private void refreshOverlay() {
        boolean enabled = FloatingControls.enabled(this);
        overlayUnavailable = enabled && !Settings.canDrawOverlays(this);
        if (!enabled || overlayUnavailable || !isCapturing()) {
            hideOverlay();
            return;
        }
        if (overlay != null) return;
        try {
            overlay = new FloatingControls(this);
            overlay.show();
        } catch (RuntimeException error) {
            Log.w("GrabadorInterno", "Floating controls unavailable", error);
            overlayUnavailable = true;
            hideOverlay();
        }
    }

    private void hideOverlay() {
        if (overlay != null) overlay.close();
        overlay = null;
    }

    private void togglePause() {
        Phase phase = status.phase() == Phase.RECORDING ? Phase.PAUSED : Phase.RECORDING;
        lastSignal = 0;
        setStatus(phase, RETRY.equals(status.message()) ? "" : status.message(), status.microphone());
        updateNotification();
    }

    private void toggleMicrophone() {
        if (status.microphone() != 0) {
            setMicrophone(0);
            return;
        }
        if (callMode || preferredMicrophone == PcmCapture.AUTOMATIC) { setMicrophone(PcmCapture.AUTOMATIC); return; }
        int builtIn = 0;
        for (AudioDeviceInfo input : Microphone.available(getSystemService(AudioManager.class))) {
            if (input.getId() == preferredMicrophone) {
                setMicrophone(preferredMicrophone);
                return;
            }
            if (input.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC && builtIn == 0) {
                builtIn = input.getId();
            }
        }
        if (builtIn != 0) {
            setMicrophone(builtIn);
        } else {
            setStatus(status.phase(), "Elige un micrófono disponible en la app.", 0);
            updateNotification();
        }
    }

    private void setMicrophone(int microphone) {
        if (microphone != 0) micRequested = true;
        if (microphone != 0) preferredMicrophone = microphone;
        setStatus(status.phase(), "", microphone);
        updateNotification();
    }

    private static final String RETRY = "Micrófono sin datos. Reintentando… Puedes elegir otra entrada.";

    private void microphoneChanged(int id, boolean available) {
        if (stopRequested || status.microphone() != id || !isCapturing()) return;
        setStatus(status.phase(), available ? "" : RETRY, id);
        updateNotification();
    }

    private void requestStop() {
        stopRequested = true;
        hideOverlay();
        setStatus(Phase.SAVING, "", 0);
        updateNotification();
    }

    private void complete(PcmCapture.Result result) {
        active = false;
        main.removeCallbacks(checkMode);
        communicationMode = false;
        hideOverlay();
        releaseWakeLock();
        String message = result.problem();
        if (result.saved() && callMode) {
            String mic = heardMic ? "con señal" : micRequested ? "sin señal" : "apagado";
            message = (message == null ? "" : message + " ") + "WhatsApp "
                    + (receivedAudio ? "con señal" : "sin señal") + " · Micrófono " + mic
                    + ". Revisa los canales en Grabaciones.";
        } else if (result.saved() && testing && message == null) {
            String mic = heardMic ? "con señal" : micRequested ? "sin señal" : "desactivado";
            message = "Prueba guardada. Micrófono " + (receivedAudio ? "con señal" : "sin señal")
                    + ". Escucha la prueba en Grabaciones.";
        } else if (result.saved()) {
            message = message == null ? "Grabación guardada." : message + " Se guardó lo grabado.";
            if (!receivedAudio) message += " No se detectó señal del micrófono.";
        } else if (message == null) {
            message = "Grabación detenida antes de guardar audio.";
        }
        testing = false;
        setStatus(Phase.IDLE, message, 0);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    private static void setStatus(Phase phase, String message, int microphone) {
        status = new Status(phase, message, microphone, status.revision() + 1);
    }

    @Override public void onDestroy() {
        stopRequested = true;
        main.removeCallbacks(checkMode);
        hideOverlay();
        releaseWakeLock();
        super.onDestroy();
    }
}
