package com.grabadorinterno.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends ProtectedActivity {
    private static final int BACKGROUND = 0xff101721;
    private static final int SURFACE = 0xff192431;
    private static final int BORDER = 0xff304255;
    private static final int TEXT = 0xfff2f6f9;
    private static final int MUTED = 0xffafbdce;
    private static final int ACCENT = 0xff72e7cd;
    private static final int STOP_COLOR = 0xffffadac;
    private static final int RECORD_PERMISSION = 21;
    private static final int SELECT_CALL = 23;
    private static final int EXPORT_AUDIO = 24, IMPORT_AUDIO = 25;
    private Button copies;
    private Runnable afterUnlock;
    private boolean transferring;
    private boolean callMic = true;
    private Button privacy;
    private boolean checkingPending;

    @Override protected void onUnlocked() {
        if (afterUnlock != null) {
            Runnable pending = afterUnlock;
            afterUnlock = null;
            pending.run();
        }
        if (checkingPending) return;
        checkingPending = true;
        Context app = getApplicationContext();
        new Thread(() -> {
            CaptureStore.Recovery result = CaptureStore.recover(app);
            handler.post(() -> {
                checkingPending = false;
                if (!unlocked()) return;
                if (result.recovered() > 0) loadLibrary();
                if (result.recovered() + result.pending() > 0) {
                    Toast.makeText(this, "Grabaciones recuperadas: " + result.recovered()
                            + ". Pendientes: " + result.pending()
                            + (result.pending() == 0 ? "" : ". Revisa el espacio y vuelve a abrir la app."),
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "recuperar-audio").start();
    }
    private enum Mode {
        MEETING("Reunión presencial"), CALL("WhatsApp");
        final String label;
        Mode(String label) { this.label = label; }
    }
    private Mode mode;
    private final List<Button> modes = new ArrayList<>();
    private LinearLayout recorderPanel;
    private LinearLayout callPanel;
    private TextView modeInfo;
    private Button engine;
    private Button test;
    private boolean pendingTest;
    private static final String DISCONNECTED = "Micrófono desconectado. Elige otra entrada.";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioManager audioManager;
    private TextView state;
    private TextView clock;
    private TextView message;
    private Button source;
    private CheckBox shorten;
    private Button overlayPermission;
    private final Set<Uri> selected = new HashSet<>();
    private TextView libraryTitle;
    private ImageButton delete;
    private ImageButton editSelected;
    private ImageButton record;
    private ImageButton stop;
    private ProgressBar systemMeter;
    private ProgressBar micMeter;
    private LinearLayout meters;
    private LinearLayout library;
    private int selectedDevice;
    private int pendingDevice;
    private int lastRevision = -1;
    private boolean authorizing;
    private long startDeadline;
    private String localMessage = "";
    private MediaPlayer player;
    private Uri playing;
    private ImageButton playbackButton;

    private final AudioDeviceCallback devicesChanged = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] devices) { updateSource(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) { updateSource(); }
    };

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            updateCapture();
            handler.postDelayed(this, 120);
        }
    };

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        audioManager = getSystemService(AudioManager.class);
        try { mode = Mode.valueOf(getPreferences(MODE_PRIVATE).getString("mode", Mode.MEETING.name())); }
        catch (IllegalArgumentException old) { mode = Mode.MEETING; }
        if (saved != null) {
            ArrayList<String> selection = saved.getStringArrayList("selected");
            if (selection != null) for (String uri : selection) selected.add(Uri.parse(uri));
            selectedDevice = saved.getInt("device");
            pendingDevice = saved.getInt("pendingDevice");
            authorizing = saved.getBoolean("authorizing");
            pendingTest = saved.getBoolean("test");
            callMic = saved.getBoolean("callMic", true);
        }
        createScreen();
    }

    private void createScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.setClipToPadding(false);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((view, windowInsets) -> {
                android.graphics.Insets safe = windowInsets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return windowInsets;
            });
        }
        LinearLayout page = column();
        page.setPadding(dp(22), dp(24), dp(22), dp(24));
        scroll.addView(page);
        setContentView(scroll);

        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(text(getString(R.string.app_name), 24, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        privacy = button("Guía", SURFACE, ACCENT);
        privacy.setTextSize(13);
        privacy.setOnClickListener(v -> openGuide());
        heading.addView(privacy);
        add(page, heading, 0);
        LinearLayout tabs = new LinearLayout(this);
        tabs.setBackground(shape(SURFACE, 15, BORDER));
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (Mode option : Mode.values()) {
            Button tab = button(option.label, SURFACE, TEXT);
            tab.setTextSize(13);
            tab.setPadding(dp(2), dp(6), dp(2), dp(6));
            tab.setOnClickListener(view -> {
                stopPlayback();
                getPreferences(MODE_PRIVATE).edit().putString("mode", option.name()).apply();
                localMessage = "";
                showMode(option);
            });
            modes.add(tab);
            tabs.addView(tab, new LinearLayout.LayoutParams(0, -2, 1));
        }
        add(page, tabs, 15);
        modeInfo = text("", 14, MUTED, false);
        add(page, modeInfo, 11);
        recorderPanel = column();
        add(page, recorderPanel, 0);

        LinearLayout panel = column();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(dp(18), dp(20), dp(18), dp(18));
        panel.setBackground(shape(SURFACE, 24, BORDER));
        add(recorderPanel, panel, 14);

        state = text("Listo para grabar", 14, ACCENT, true);
        state.setGravity(Gravity.CENTER);
        add(panel, state, 0);
        clock = text("00:00", 53, TEXT, false);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clock.setFontFeatureSettings("tnum");
        clock.setGravity(Gravity.CENTER);
        add(panel, clock, 2);
        meters = column();
        systemMeter = addMeter("WhatsApp", ACCENT);
        micMeter = addMeter("Micrófono", 0xffa1c4ff);
        add(panel, meters, 4);
        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER);
        record = iconButton(R.drawable.ic_record, "Iniciar grabación", ACCENT, BACKGROUND);
        record.setOnClickListener(view -> {
            if (capturing(RecordingService.status.phase())) {
                sendControl(RecordingService.TOGGLE_PAUSE);
            } else {
                if (mode == Mode.CALL) startWhatsApp(false);
                else requestCapture(false);
            }
        });
        stop = iconButton(R.drawable.ic_stop, "Detener y guardar", STOP_COLOR, BACKGROUND);
        stop.setOnClickListener(view -> sendControl(RecordingService.STOP));
        transport.addView(record, new LinearLayout.LayoutParams(dp(66), dp(56)));
        LinearLayout.LayoutParams stopSize = new LinearLayout.LayoutParams(dp(56), dp(56));
        stopSize.setMarginStart(dp(10));
        transport.addView(stop, stopSize);
        stop.setVisibility(View.GONE);
        add(panel, transport, 18);
        message = text("", 14, MUTED, false);
        message.setGravity(Gravity.CENTER);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(panel, message, 10);

        test = button("Probar audio · 10 s", SURFACE, ACCENT);
        test.setOnClickListener(v -> {
            if (mode == Mode.CALL) startWhatsApp(true);
            else requestCapture(true);
        });
        add(panel, test, 8);
        add(recorderPanel, text("Micrófono", 17, TEXT, true), 16);
        source = button("Micrófono del celular  ▾", SURFACE, TEXT);
        source.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        source.setOnClickListener(view -> chooseSource());
        add(recorderPanel, source, 7);
        shorten = new CheckBox(this);
        shorten.setText("Acortar pausas largas (reunión)");
        shorten.setTextColor(TEXT);
        shorten.setTextSize(15);
        shorten.setMinHeight(dp(48));
        shorten.setChecked(getPreferences(MODE_PRIVATE).getBoolean("shorten", false));
        shorten.setOnCheckedChangeListener((b, checked) ->
                getPreferences(MODE_PRIVATE).edit().putBoolean("shorten", checked).apply());
        add(recorderPanel, shorten, 8);
        CheckBox floating = new CheckBox(this);
        floating.setText("Controles flotantes al grabar");
        floating.setTextColor(TEXT);
        floating.setTextSize(15);
        floating.setMinHeight(dp(48));
        floating.setChecked(FloatingControls.enabled(this));
        floating.setOnCheckedChangeListener((button, checked) -> {
            FloatingControls.setEnabled(this, checked);
            if (capturing(RecordingService.status.phase())) sendControl(RecordingService.REFRESH_OVERLAY);
            if (!checked) overlayPermission.setVisibility(View.GONE);
        });
        add(recorderPanel, floating, 4);
        overlayPermission = button("Permitir mostrar sobre otras apps", BORDER, ACCENT);
        overlayPermission.setVisibility(View.GONE);
        overlayPermission.setOnClickListener(view -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (android.content.ActivityNotFoundException missing) {
                Toast.makeText(this, "Busca Mostrar sobre otras apps en Ajustes.", Toast.LENGTH_LONG).show();
            }
        });
        add(recorderPanel, overlayPermission, 4);

        callPanel = column();
        callPanel.setBackground(shape(SURFACE, 22, BORDER));
        callPanel.setPadding(dp(16), dp(16), dp(16), dp(16));
        add(callPanel, text("Módulo de WhatsApp", 17, TEXT, true), 0);
        add(callPanel, text("WhatsApp personal · Android 14 o posterior. Activa el módulo en Gestionar acceso. La app no cambia la depuración del teléfono.", 14, MUTED, false), 7);
        engine = button("Sin activar", BORDER, TEXT);
        engine.setOnClickListener(v -> setup());
        add(callPanel, engine, 12);
        Button choose = button("Analizar o importar audio", ACCENT, BACKGROUND);
        choose.setOnClickListener(v -> {
            stopPlayback();
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,
                            new String[]{"audio/*", "application/ogg", "application/octet-stream"});
            startActivityForResult(picker, SELECT_CALL);
        });
        add(callPanel, choose, 12);
        page.addView(callPanel, page.indexOfChild(recorderPanel), new LinearLayout.LayoutParams(-1, -2));
        showMode(mode);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        libraryTitle = text("Grabaciones", 21, TEXT, true);
        titleRow.addView(libraryTitle, new LinearLayout.LayoutParams(0, -2, 1));
        editSelected = iconButton(R.drawable.ic_cut, "Editar selección", BORDER, TEXT);
        delete = iconButton(R.drawable.ic_delete, "Borrar selección", BORDER, STOP_COLOR);
        delete.setOnClickListener(view -> confirmDelete());
        titleRow.addView(editSelected, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout.LayoutParams trashSize = new LinearLayout.LayoutParams(dp(48), dp(48));
        trashSize.setMarginStart(dp(8));
        titleRow.addView(delete, trashSize);
        add(page, titleRow, 20);
        copies = button("Copia y restauración de audios", BORDER, ACCENT);
        copies.setOnClickListener(v -> chooseTransfer());
        add(page, copies, 8);
        library = column();
        add(page, library, 3);
    }

    private void showMode(Mode selectedMode) {
        mode = selectedMode;
        for (int i = 0; i < modes.size(); i++) {
            boolean selectedTab = i == mode.ordinal();
            Button tab = modes.get(i);
            tab.setSelected(selectedTab);
            tab.setTextColor(selectedTab ? BACKGROUND : MUTED);
            tab.setBackground(touchBackground(selectedTab ? ACCENT : SURFACE));
        }
        modeInfo.setText(switch (mode) {
            case MEETING -> "Graba con el micrófono · voz en mono · 48 kbps con nivelación de volumen.";
            case CALL -> "Llamadas de WhatsApp · tu voz y la de la otra persona en canales separados.";
        });
        updateSource();
        callPanel.setVisibility(mode == Mode.CALL ? View.VISIBLE : View.GONE);
        shorten.setVisibility(mode == Mode.MEETING ? View.VISIBLE : View.GONE);
        ((View) systemMeter.getParent()).setVisibility(mode == Mode.CALL ? View.VISIBLE : View.GONE);
    }

    private void openGuide() {
        try (var input = getAssets().open("guia.txt");
             var reader = new java.io.BufferedReader(new java.io.InputStreamReader(input, java.nio.charset.StandardCharsets.UTF_8))) {
            ScrollView scroll = new ScrollView(this);
            LinearLayout content = column();
            scroll.addView(content);
            content.setPadding(dp(20),dp(8),dp(20),dp(20));
            String line;
            while ((line=reader.readLine()) != null) {
                if (line.isEmpty()) continue;
                boolean heading = line.startsWith("#");
                add(content,text(line.replaceFirst("^#+ ","").replace("**","").replace("`",""),
                        heading ? 18 : 15, heading ? ACCENT : TEXT, heading), heading ? 18 : 9);
            }
            new AlertDialog.Builder(this).setView(scroll).setPositiveButton("Cerrar",null).show();
        } catch (IOException e) { Toast.makeText(this,"No se pudo abrir la guía.",Toast.LENGTH_SHORT).show(); }
    }

    private void setup() {
        if (!unlocked() || RecordingService.status.phase() != RecordingService.Phase.IDLE || authorizing) return;
        stopPlayback();
        startActivity(new Intent(this, SetupActivity.class));
    }

    private void startWhatsApp(boolean isTest) {
        if (!unlocked()) return;
        if (CallAccess.ready()) requestCapture(isTest);
        else setup();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (RecordingService.status.phase() != RecordingService.Phase.IDLE) {
            showMode(RecordingService.callMode ? Mode.CALL : Mode.MEETING);
        }
        audioManager.registerAudioDeviceCallback(devicesChanged, handler);
        if (capturing(RecordingService.status.phase())) sendControl(RecordingService.REFRESH_OVERLAY);
        updateSource();
        if (RecordingService.status.phase() != RecordingService.Phase.IDLE) loadLibrary();
        lastRevision = -1;
        refresh.run();
    }

    @Override
    protected void onPause() {
        stopPlayback();
        handler.removeCallbacks(refresh);
        audioManager.unregisterAudioDeviceCallback(devicesChanged);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopPlayback();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        ArrayList<String> selection = new ArrayList<>();
        for (Uri uri : selected) selection.add(uri.toString());
        out.putStringArrayList("selected", selection);
        out.putInt("device", selectedDevice);
        out.putInt("pendingDevice", pendingDevice);
        out.putBoolean("authorizing", authorizing);
        out.putBoolean("test", pendingTest);
        out.putBoolean("callMic", callMic);
        super.onSaveInstanceState(out);
    }

    private void chooseSource() {
        if (mode == Mode.CALL) {
            callMic = currentDevice() == 0;
            if (capturing(RecordingService.status.phase())) sendControl(RecordingService.TOGGLE_MIC);
            updateSource();
            return;
        }
        List<AudioDeviceInfo> devices = Microphone.available(audioManager);
        String[] choices = new String[devices.size() + 1];
        choices[0] = "Automático · micrófono del celular";
        int current = currentDevice();
        int checked = current == PcmCapture.AUTOMATIC ? 0 : -1;
        for (int i = 0; i < devices.size(); i++) {
            AudioDeviceInfo device = devices.get(i);
            choices[i + 1] = Microphone.label(device);
            if (device.getId() == current) checked = i + 1;
        }
        new AlertDialog.Builder(this).setTitle("Entrada de micrófono")
                .setSingleChoiceItems(choices, checked, (dialog, choice) -> {
                    selectedDevice = choice == 0 ? 0 : devices.get(choice - 1).getId();
                    localMessage = "";
                    if (capturing(RecordingService.status.phase())) {
                        startService(new Intent(this, RecordingService.class)
                                .setAction(RecordingService.SET_MIC)
                                .putExtra(RecordingService.MICROPHONE,
                                        selectedDevice == 0 ? PcmCapture.AUTOMATIC : selectedDevice));
                    }
                    updateSource();
                    dialog.dismiss();
                })
                .setNegativeButton("Cancelar", null).show();
    }

    private int currentDevice() {
        RecordingService.Status status = RecordingService.status;
        return capturing(status.phase()) ? status.microphone() : mode == Mode.CALL ? (callMic ? -1 : 0)
                : selectedDevice == 0 ? PcmCapture.AUTOMATIC : selectedDevice;
    }

    private static boolean capturing(RecordingService.Phase phase) {
        return phase == RecordingService.Phase.RECORDING || phase == RecordingService.Phase.PAUSED;
    }

    private void sendControl(String action) {
        startService(new Intent(this, RecordingService.class).setAction(action));
    }

    private AudioDeviceInfo selectedInput(int id) {
        return Microphone.available(audioManager).stream()
                .filter(device -> device.getId() == id).findFirst().orElse(null);
    }

    private void updateSource() {
        int current = currentDevice();
        if (mode == Mode.CALL) {
            source.setText(current == 0 ? "Apagado · Toca para activar" : "Automático · Toca para apagar");
            return;
        }
        if (current == PcmCapture.AUTOMATIC || current == 0) {
            source.setText((current == 0 ? "Silenciado" : "Micrófono del celular") + "  ▾");
            if (DISCONNECTED.equals(localMessage)) localMessage = "";
            return;
        }
        AudioDeviceInfo input = selectedInput(current);
        if (input == null) {
            source.setText("Micrófono desconectado  ▾");
        } else {
            source.setText(Microphone.label(input) + "  ▾");
            if (DISCONNECTED.equals(localMessage)) localMessage = "";
        }
    }

    private void requestCapture(boolean testAudio) {
        if (!unlocked() || authorizing || RecordingService.status.phase() != RecordingService.Phase.IDLE) return;
        if (mode != Mode.CALL && selectedDevice != 0 && selectedInput(selectedDevice) == null) {
            localMessage = DISCONNECTED;
            return;
        }
        localMessage = "";
        pendingDevice = currentDevice();
        pendingTest = testAudio;
        stopPlayback();
        authorizing = true;
        boolean needsAudio = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED;
        boolean needsNotifications = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("askedNotifications", false);
        if (needsNotifications) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotifications", true).apply();
        }
        if (needsAudio || needsNotifications) {
            if (needsAudio && needsNotifications) {
                requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.POST_NOTIFICATIONS}, RECORD_PERMISSION);
            } else {
                requestPermissions(new String[] {needsAudio ? Manifest.permission.RECORD_AUDIO
                        : Manifest.permission.POST_NOTIFICATIONS}, RECORD_PERMISSION);
            }
        } else {
            launchConsent();
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != RECORD_PERMISSION) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            launchConsent();
        } else {
            authorizing = false;
            localMessage = "Concede el permiso de audio para iniciar la captura.";
        }
    }

    private void launchConsent() {
        authorizing = false;
        beginRecording();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EXPORT_AUDIO || request == IMPORT_AUDIO) {
            if (result != RESULT_OK || data == null) return;
            List<Uri> selectedFiles = new ArrayList<>();
            if (data.getData() != null) selectedFiles.add(data.getData());
            ClipData clips = data.getClipData();
            if (clips != null) {
                for (int i = 0; i < clips.getItemCount(); i++) {
                    Uri u = clips.getItemAt(i).getUri();
                    if (u != null && !selectedFiles.contains(u)) selectedFiles.add(u);
                }
            }
            if (selectedFiles.isEmpty()) return;
            Runnable action = () -> transfer(request == EXPORT_AUDIO, selectedFiles);
            if (unlocked()) action.run();
            else afterUnlock = action;
            return;
        }
        if (request == SELECT_CALL) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                startActivity(new Intent(this, CallActivity.class).setData(data.getData())
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            }
            return;
        }
    }

    private void chooseTransfer() {
        if (!unlocked() || transferring || RecordingService.status.phase() != RecordingService.Phase.IDLE) return;
        new AlertDialog.Builder(this).setTitle("Copia y restauración")
                .setMessage("Exportar copia todos los audios privados a la carpeta que elijas. Los archivos M4A quedan fuera del bloqueo de la app. Elige una carpeta privada y revisa las copias antes de desinstalar. Restaurar omite las copias idénticas. Deja libre el tamaño de los archivos más 1 MiB. Conserva los originales.")
                .setPositiveButton("Exportar todo", (d, w) -> {
                    if (unlocked()) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), EXPORT_AUDIO);
                })
                .setNeutralButton("Restaurar", (d, w) -> {
                    if (unlocked()) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), IMPORT_AUDIO);
                })
                .setNegativeButton("Cancelar", null).show();
    }

    private void transfer(boolean exporting, List<Uri> selectedFiles) {
        if (!unlocked() || transferring) return;
        transferring = true;
        copies.setText(exporting ? "Verificando copias…" : "Restaurando audios…");
        Context app = getApplicationContext();
        new Thread(() -> {
            String summary;
            try {
                List<RecordingFiles.Entry> entries = new ArrayList<>();
                if (exporting) PrivateAudio.append(app, entries);
                int total = exporting ? entries.size() : selectedFiles.size();
                if (exporting) {
                    int count = AudioTransfer.export(app, selectedFiles.get(0), entries);
                    summary = "Copias verificadas: " + count + " de " + total
                            + (count == total ? "." : ". Conserva los originales y revisa el espacio.");
                } else {
                    var result = AudioTransfer.restoreReport(app, selectedFiles);
                    summary = "Audios restaurados: " + result.imported() + " de " + total
                            + ". Ya presentes: " + result.duplicates() + ". Sin espacio: " + result.lowSpace() + "."
                            + (result.imported() + result.duplicates() == total ? ""
                               : " Conserva los originales. Revisa el formato M4A y deja libre el tamaño de la copia más 1 MiB.");
                }
            } catch (RuntimeException error) {
                summary = "No se completó la operación. Conserva los archivos originales.";
            }
            String result = summary;
            handler.post(() -> {
                transferring = false;
                if (isDestroyed() || isFinishing()) return;
                copies.setText("Copia y restauración de audios");
                Runnable done = () -> {
                    loadLibrary();
                    new AlertDialog.Builder(this).setMessage(result).setPositiveButton("Cerrar", null).show();
                };
                if (unlocked()) done.run(); else afterUnlock = done;
            });
        }, "copiar-audios").start();
    }

    private void beginRecording() {
        try {
            startForegroundService(new Intent(this, RecordingService.class)
                    .setAction(RecordingService.START)
                    .putExtra(RecordingService.MICROPHONE, pendingDevice)
                    .putExtra(RecordingService.MEETING, mode == Mode.MEETING)
                    .putExtra(RecordingService.CALL, mode == Mode.CALL)
                    .putExtra(RecordingService.TEST, pendingTest)
                    .putExtra(RecordingService.SHORTEN, shorten.isChecked()));
            startDeadline = SystemClock.elapsedRealtime() + 3_000;
        } catch (RuntimeException failure) {
            localMessage = "No se pudo iniciar la grabación.";
        }
    }

    private void updateCapture() {
        RecordingService.Status status = RecordingService.status;
        RecordingService.Phase phase = status.phase();
        long now = SystemClock.elapsedRealtime();
        if (phase != RecordingService.Phase.IDLE || status.revision() > 0 && status.revision() != lastRevision) {
            startDeadline = 0;
        }
        boolean waiting = authorizing || now < startDeadline;
        boolean recording = phase == RecordingService.Phase.RECORDING;
        boolean paused = phase == RecordingService.Phase.PAUSED;
        boolean active = capturing(phase);
        boolean idle = phase == RecordingService.Phase.IDLE && !waiting;
        String stateText = switch (phase) {
            case STARTING -> "Iniciando captura";
            case RECORDING -> RecordingService.testing ? "● Prueba de 10 s" : "● Grabando";
            case PAUSED -> "En pausa";
            case SAVING -> "Guardando";
            case IDLE -> waiting ? "Iniciando captura" : "Listo para grabar";
        };
        if (mode == Mode.CALL) {
            boolean ready = CallAccess.ready();
            callPanel.setVisibility(idle ? View.VISIBLE : View.GONE);
            boolean activating = AutoActivation.busy();
            setText(engine, "Gestionar acceso");
            engine.setEnabled(idle && !activating);
            if (ready && localMessage.startsWith("Activ")) localMessage = "";
            if (idle) stateText = ready ? "WhatsApp · Listo para grabar" : activating ? AutoActivation.progress : "WhatsApp · Activa el módulo para grabar";
            if (recording && RecordingService.recordedMs == 0) stateText = "Esperando llamada de WhatsApp";
        }
        setText(state, stateText);
        setText(clock, elapsed(waiting ? 0 : RecordingService.recordedMs));
        setIcon(record, recording ? R.drawable.ic_pause : paused ? R.drawable.ic_play : R.drawable.ic_record,
                recording ? "Pausar" : paused ? "Reanudar" : "Iniciar grabación");
        copies.setEnabled(idle && !transferring);
        record.setEnabled((idle && !transferring) || active);
        test.setVisibility(idle && !transferring ? View.VISIBLE : View.GONE);
        for (Button tab : modes) tab.setEnabled(idle);
        stop.setVisibility(active ? View.VISIBLE : View.GONE);
        source.setEnabled(idle || active);
        shorten.setEnabled(idle);
        String detail = localMessage.isEmpty() && !waiting ? status.message() : localMessage;
        if (recording && mode == Mode.CALL) {
            detail = RecordingService.recordedMs == 0 ? (RecordingService.testing ? "Prueba de 10 s. Vuelve a WhatsApp." : "Vuelve a WhatsApp. La app espera la llamada hasta 5 min.")
                    : (RecordingService.internalSignal() ? "WhatsApp con señal" : "WhatsApp sin señal")
                    + (status.microphone() == 0 ? " · Micrófono apagado" : RecordingService.micPeak > 100 ? " · Micrófono con señal" : " · Micrófono sin señal");
        } else if (recording && detail.isEmpty()) {
            detail = status.microphone() == 0 ? "Micrófono silenciado"
                    : RecordingService.internalSignal() ? "Micrófono con señal" : "Micrófono sin señal";
        }
        overlayPermission.setVisibility(active && RecordingService.overlayUnavailable ? View.VISIBLE : View.GONE);
        setText(message, detail);
        message.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
        meters.setVisibility(active ? View.VISIBLE : View.GONE);
        updateMeter(systemMeter, recording ? RecordingService.systemPeak : 0);
        updateMeter(micMeter, recording && status.microphone() != 0 ? RecordingService.micPeak : 0);
        if (status.revision() != lastRevision) {
            lastRevision = status.revision();
            updateSource();
            if (phase == RecordingService.Phase.IDLE) loadLibrary();
        }
    }

    private ProgressBar addMeter(String label, int color) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(label, 13, MUTED, false), new LinearLayout.LayoutParams(dp(92), -2));
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setContentDescription(label);
        bar.setProgressTintList(ColorStateList.valueOf(color));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(BORDER));
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(10), 1));
        add(meters, row, 3);
        return bar;
    }

    private static void updateMeter(ProgressBar bar, int peak) {
        int percent = Math.round(100 * (float) Math.sqrt(peak / 32768.0));
        bar.setProgress(Math.max(percent, bar.getProgress() - 12));
    }

    private void loadLibrary() {
        stopPlayback();
        library.removeAllViews();
        updateSelection();
        List<RecordingFiles.Entry> entries;
        try {
            entries = RecordingFiles.list(this);
        } catch (RuntimeException failure) {
            add(library, text("No se pudieron cargar las grabaciones.", 14, MUTED, false), 9);
            return;
        }
        Set<Uri> existing = new HashSet<>();
        for (RecordingFiles.Entry entry : entries) existing.add(entry.uri());
        selected.retainAll(existing);
        updateSelection();
        editSelected.setOnClickListener(view -> {
            for (RecordingFiles.Entry item : entries) {
                if (selected.contains(item.uri())) {
                    edit(item);
                    break;
                }
            }
        });
        if (entries.isEmpty()) {
            add(library, text("Aún no tienes grabaciones.", 14, MUTED, false), 9);
            return;
        }
        for (RecordingFiles.Entry item : entries) {
            LinearLayout card = column();
            card.setPadding(dp(13), dp(10), dp(13), dp(9));
            card.setBackground(shape(SURFACE, 15, BORDER));
            String name = item.name() == null ? "Grabación" : item.name().replaceFirst("\\.m4a$", "");
            CheckBox check = new CheckBox(this);
            check.setText(name);
            check.setTextSize(15);
            check.setTextColor(TEXT);
            check.setMinHeight(dp(44));
            check.setChecked(selected.contains(item.uri()));
            check.setOnCheckedChangeListener((button, checked) -> {
                if (checked) selected.add(item.uri());
                else selected.remove(item.uri());
                updateSelection();
            });
            add(card, check, 0);
            String size = item.bytes() >= 1_000_000
                    ? String.format(Locale.getDefault(), "%.1f MB", item.bytes() / 1_000_000.0)
                    : String.format(Locale.getDefault(), "%.0f KB", item.bytes() / 1_000.0);
            add(card, text(elapsed(item.durationMs()) + "  ·  " + size + (PrivateAudio.owns(item.uri()) ? "  ·  Privada" : "  ·  Música"), 13, MUTED, false), 4);
            LinearLayout actions = new LinearLayout(this);
            actions.setGravity(Gravity.END);
            ImageButton play = iconButton(R.drawable.ic_play, "Reproducir", BORDER, TEXT);
            play.setOnClickListener(view -> play(item.uri(), play));
            ImageButton share = iconButton(R.drawable.ic_share, "Compartir", BORDER, TEXT);
            share.setOnClickListener(view -> share(item));
            ImageButton cut = iconButton(R.drawable.ic_cut, "Recortar o acortar silencios", BORDER, TEXT);
            cut.setOnClickListener(view -> edit(item));
            actions.addView(play, new LinearLayout.LayoutParams(dp(48), dp(48)));
            LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(dp(48), dp(48));
            spacing.setMarginStart(dp(8));
            actions.addView(cut, new LinearLayout.LayoutParams(spacing));
            actions.addView(share, spacing);
            if (PrivateAudio.owns(item.uri()) && name.contains("WhatsApp")) {
                Button review = button("Canales", BORDER, ACCENT);
                review.setOnClickListener(v -> {
                    if (RecordingService.status.phase() != RecordingService.Phase.IDLE) return;
                    stopPlayback();
                    startActivity(new Intent(this, CallActivity.class).setData(item.uri()).putExtra("separated", true));
                });
                actions.addView(review, 0, new LinearLayout.LayoutParams(0, dp(48), 1));
            }
            add(card, actions, 9);
            add(library, card, 8);
        }
    }

    private void updateSelection() {
        libraryTitle.setText(selected.isEmpty() ? "Grabaciones" : "Marcadas (" + selected.size() + ")");
        delete.setVisibility(selected.isEmpty() ? View.GONE : View.VISIBLE);
        editSelected.setVisibility(selected.size() == 1 ? View.VISIBLE : View.GONE);
    }

    private void edit(RecordingFiles.Entry item) {
        if (RecordingService.status.phase() != RecordingService.Phase.IDLE) {
            Toast.makeText(this, "Detén la grabación antes de editar.", Toast.LENGTH_SHORT).show();
            return;
        }
        stopPlayback();
        startActivity(new Intent(this, EditorActivity.class).setData(item.uri())
                .putExtra("name", item.name()).putExtra("duration", (int) item.durationMs()));
    }

    private void confirmDelete() {
        if (transferring) return;
        Set<Uri> targets = new HashSet<>(selected);
        if (targets.isEmpty()) return;
        String prompt = targets.size() == 1 ? "¿Borrar la grabación marcada?"
                : "¿Borrar las " + targets.size() + " grabaciones marcadas?";
        new AlertDialog.Builder(this).setTitle(prompt)
                .setMessage("Los archivos se eliminarán del celular de forma permanente.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Borrar", (dialog, which) -> {
                    stopPlayback();
                    int removed = 0;
                    for (Uri uri : targets) {
                        try {
                            if (getContentResolver().delete(uri, null, null) == 1) {
                                removed++;
                                selected.remove(uri);
                            }
                        } catch (RuntimeException failure) {
                            android.util.Log.w("GrabadorInterno", "Could not delete recording", failure);
                        }
                    }
                    loadLibrary();
                    String result = removed == targets.size() ? "Grabaciones eliminadas."
                            : "Se borraron " + removed + " de " + targets.size() + " grabaciones.";
                    Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
                }).show();
    }

    private void play(Uri uri, ImageButton button) {
        if (RecordingService.status.phase() != RecordingService.Phase.IDLE || authorizing
                || SystemClock.elapsedRealtime() < startDeadline) {
            Toast.makeText(this, "Detén la grabación para reproducir audio.", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean same = uri.equals(playing);
        stopPlayback();
        if (same) return;
        playing = uri;
        playbackButton = button;
        setIcon(button, R.drawable.ic_stop, "Detener reproducción");
        player = new MediaPlayer();
        try {
            player.setDataSource(this, uri);
            player.setOnPreparedListener(prepared -> { if (prepared == player) prepared.start(); });
            player.setOnCompletionListener(finished -> { if (finished == player) stopPlayback(); });
            player.setOnErrorListener((failed, what, extra) -> {
                if (failed == player) playbackError();
                return true;
            });
            player.prepareAsync();
        } catch (IOException | RuntimeException failure) {
            playbackError();
        }
    }

    private void playbackError() {
        stopPlayback();
        Toast.makeText(this, "No se pudo reproducir el archivo.", Toast.LENGTH_SHORT).show();
    }

    private void stopPlayback() {
        if (player != null) player.release();
        if (playbackButton != null) setIcon(playbackButton, R.drawable.ic_play, "Reproducir");
        player = null;
        playing = null;
        playbackButton = null;
    }

    private void share(RecordingFiles.Entry item) {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(RecordingFiles.MIME)
                .putExtra(Intent.EXTRA_STREAM, item.uri())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newUri(getContentResolver(), item.name(), item.uri()));
        startActivity(Intent.createChooser(send, "Compartir grabación"));
    }

    private Button button(String label, int background, int foreground) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(foreground);
        button.setTextSize(14);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(14), dp(9), dp(14), dp(9));
        button.setBackground(touchBackground(background));
        button.setStateListAnimator(null);
        return button;
    }

    private ImageButton iconButton(int image, String label, int background, int foreground) {
        ImageButton button = new ImageButton(this);
        button.setImageTintList(ColorStateList.valueOf(foreground));
        button.setBackground(touchBackground(background));
        button.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        setIcon(button, image, label);
        return button;
    }

    private static void setIcon(ImageButton button, int image, String label) {
        if (Integer.valueOf(image).equals(button.getTag())) return;
        button.setTag(image);
        button.setImageResource(image);
        button.setContentDescription(label);
        button.setTooltipText(label);
    }

    private RippleDrawable touchBackground(int color) {
        return new RippleDrawable(ColorStateList.valueOf(0x3499aab4),
                shape(color, 13, Color.TRANSPARENT), null);
    }

    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void add(LinearLayout parent, View view, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(view, params);
    }

    private int dp(int size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }

    private static void setText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    static String elapsed(long millis) {
        long seconds = Math.max(0, millis) / 1_000;
        if (seconds >= 3_600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d",
                    seconds / 3_600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }
}
