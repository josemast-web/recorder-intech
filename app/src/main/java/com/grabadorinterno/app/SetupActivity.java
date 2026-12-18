package com.grabadorinterno.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.provider.Settings;
import android.text.*;

import android.view.*;
import android.widget.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import io.github.muntashirakon.adb.LocalActivation;

public final class SetupActivity extends ProtectedActivity {
    private static final int TEXT=0xfff2f6f9, MUTED=0xffbecddd, BG=0xff101721,
            CARD=0xff192431, EDGE=0xff304255, GREEN=0xff72e7cd;
    static volatile String message = "";
    private static final AtomicBoolean working = new AtomicBoolean();
    private static volatile int revision;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int last = -1;
    private boolean supported, linked, oldReady;
    private LinearLayout page, first, connect;
    private TextView status, feedback;
    private EditText pairPort, code, port;
    private Button notify, submit, activate, forget, stop, back;
    private String problem = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(19),dp(12),dp(19),dp(24));
        scroll.addView(page);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((v,i) -> {
                var x=i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(x.left,x.top,x.right,x.bottom);
                return i;
            });
        }
        back = button(page, "‹  Volver a la grabadora", false, v -> finish());
        text(page, "Activación local", 27, TEXT);
        status = text(page, "", 16, GREEN);
        feedback = text(page, "", 15, TEXT);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stop = button(page, "Desactivar módulo", true, v -> {
            if (idle()) {
                CallAccess.close(CallAccess.REVOKE);
                message = "Módulo apagado. Solo se activará si lo solicitas de nuevo.";
            }
        });
        supported = Build.VERSION.SDK_INT >= 34;
        if (!supported) problem = "Las llamadas necesitan Android 14 o posterior. Puedes seguir grabando reuniones.";
        else try {
            getPackageManager().getApplicationInfo(CallAccess.TARGET, 0);
        } catch (PackageManager.NameNotFoundException e) {
            supported = false;
            problem = "Instala WhatsApp normal en el perfil principal de este celular. WhatsApp Business no es compatible.";
        }

        LinearLayout settings = card();
        text(settings,"1   Abrir depuración inalámbrica",17,TEXT);
        text(settings,"Usa una red Wi-Fi de confianza. Activa Depuración inalámbrica y anota el puerto de «Dirección IP y puerto». Es el número después de los dos puntos.",15,MUTED);
        button(settings,"Abrir opciones de desarrollador",false,v -> developers());
        button(settings,"¿Dónde se activa?",false,v -> instructions());

        first = card();
        text(first,"2   Vincular una vez",17,TEXT);
        text(first,"Solo se hace una vez. Recorder Intech guarda la clave en este teléfono.",15,MUTED);
        text(first,"Prepara la notificación. En Ajustes toca «Vincular dispositivo con código». Sin cerrar esa ventana, baja la cortina y responde con el puerto de esa ventana, un espacio y el código de 6 dígitos.",15,MUTED);
        notify = button(first,"Preparar notificación",true,v -> prepare());
        text(first,"O usa pantalla dividida",16,TEXT);
        text(first,"Mantén Ajustes y Recorder Intech visibles. Copia aquí los dos datos de la ventana de vinculación. El código caduca al cerrarla.",14,MUTED);
        pairPort = field(first,"Puerto de vinculación",5,false);
        code = field(first,"Código de 6 dígitos",6,true);
        submit = button(first,"Vincular este celular",false,v -> {
            if (!unlocked()) return;
            String p = pairPort.getText().toString();
            if (!portOK(p) || !code.getText().toString().matches("[0-9]{6}")) {
                inline("Comprueba el puerto y los seis dígitos del código."); return;
            }
            byte[] raw=code.getText().toString().getBytes(StandardCharsets.US_ASCII);
            code.getText().clear();
            PairReply.cancel(this);
            pair(this,Integer.parseInt(p),raw,null);
        });

        connect = card();
        text(connect,"3   Activar el módulo",17,TEXT);
        text(connect,"Activa tú la depuración inalámbrica en Ajustes. La aplicación solo buscará el puerto local cuando pulses Activar. Puedes desactivar el módulo aquí.",15,MUTED);
        activate = button(connect,"Activar módulo de WhatsApp",true,v -> activate());
        text(connect,"Opcional: si la búsqueda falla, escribe el puerto de «Dirección IP y puerto».",14,MUTED);
        port = field(connect,"Puerto de conexión (opcional)",5,false);

        LinearLayout tips = card();
        text(tips,"4   Comprobar ambas voces",17,TEXT);
        text(tips,"Haz una llamada, pulsa «Probar audio · 10 s» y vuelve a WhatsApp. En Grabaciones → Canales escucha cada fuente.",15,MUTED);
        text(tips,"Después de reiniciar, vuelve aquí para activar el módulo. Apaga la depuración cuando ya no la necesites.",15,MUTED);
        button(tips,"Solucionar problemas",false,v -> help());
        forget = button(page,"Eliminar vínculo de este celular",false,v -> remove());
        forget.setTextColor(0xffffb3b3);
        text(page,"Solo WhatsApp personal · Android 14 o posterior",13,MUTED);
        loadLink();
    }

    private boolean idle() {
        if (unlocked() && RecordingService.status.phase() == RecordingService.Phase.IDLE && !working.get() && !AutoActivation.busy()) return true;
        inline("Espera a que termine la operación en curso."); return false;
    }
    private void loadLink() {
        linked = AutoActivation.linked(this);
        last = revision;
    }
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("local_access", MODE_PRIVATE); }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            boolean ready=CallAccess.ready(), busy=working.get() || AutoActivation.busy();
            if (last!=revision || oldReady!=ready) loadLink();
            if (!ready && message.startsWith("Listo.")) message="Activa el módulo para la próxima llamada.";
            oldReady=ready;
            if (!busy && !"Activar módulo de WhatsApp".contentEquals(activate.getText())) activate.setText("Activar módulo de WhatsApp");
            status.setText(ready ? "Módulo listo · Sin iniciar grabación" : !supported ? "Requisito pendiente" :
                    linked ? "Clave guardada · Módulo apagado" : "Sin vincular");
            String hint = !supported ? problem : AutoActivation.busy() ? AutoActivation.progress : message;
            if (!hint.contentEquals(feedback.getText())) feedback.setText(hint);
            feedback.setVisibility(hint.isEmpty()?View.GONE:View.VISIBLE);
            stop.setVisibility(ready?View.VISIBLE:View.GONE);
            first.setVisibility(supported && !ready && !linked ? View.VISIBLE : View.GONE);
            connect.setVisibility(supported && !ready && linked ? View.VISIBLE : View.GONE);
            forget.setVisibility(linked || prefs(SetupActivity.this).getBoolean("pending",false)?View.VISIBLE:View.GONE);
            for (Button b : new Button[]{notify,submit,activate,forget,stop}) b.setEnabled(!busy);
            ui.postDelayed(this,400);
        }
    };
    @Override protected void onResume() {
        super.onResume();
        loadLink();
        refresh.run();
    }
    @Override protected void onPause() { ui.removeCallbacks(refresh); super.onPause(); }
    @Override protected void onDestroy() {
        if (isFinishing()) PairReply.cancel(this);
        super.onDestroy();
    }
    static boolean portOK(String p) {
        return p.matches("[0-9]{4,5}") && Integer.parseInt(p)>=1024 && Integer.parseInt(p)<=65535;
    }
    private void inline(String s) { message=s; Toast.makeText(this,s,Toast.LENGTH_LONG).show(); }
    private void prepare() {
        if (!idle()) return;
        if (Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},71);
            return;
        }
        if (PairReply.prepare(this)) {
            message="Notificación lista por 3 minutos. En Ajustes abre Depuración inalámbrica y solicita un código de vinculación.";
            developers();
        } else inline("Activa las notificaciones de Recorder Intech o usa pantalla dividida.");
    }
    @Override public void onRequestPermissionsResult(int id,String[] names,int[] results) {
        super.onRequestPermissionsResult(id,names,results);
        if (id==71 && results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED) prepare();
        else if (id==71) inline("Usa pantalla dividida o activa las notificaciones.");
    }
    static void pair(Context c,int number,byte[] secret,Runnable done) {
        Context app=c.getApplicationContext();
        if (working.getAndSet(true)) {
            Arrays.fill(secret,(byte)0);
            if (done!=null) done.run();
            return;
        }
        message="Vinculando este celular…";
        new Thread(() -> {
            try {
                if (prefs(app).getBoolean("linked",false) || CallAccess.ready()) return;
                prefs(app).edit().putBoolean("pending",true).apply();
                LocalActivation.pair(number,secret);
                prefs(app).edit().putBoolean("linked",true).remove("pending").apply();
                message="Vínculo creado. Pulsa Activar para iniciar el módulo.";
            } catch (Exception e) {
                message="No se pudo vincular. Solicita otro código y comprueba el puerto de la ventana de vinculación.";
            } finally {
                Arrays.fill(secret,(byte)0);
                revision++;
                working.set(false);
                if (done!=null) done.run();
            }
        },"PairLocal").start();
    }

    private void activate() {
        if (!unlocked() || !supported || !idle() || !linked || CallAccess.ready()) return;
        String p=port.getText().toString();
        if (p.isEmpty()) {
            message="Activando el módulo…";
            activate.setText("Activando…");
            AutoActivation.start(this, ok -> ui.post(() -> {
                message = ok ? "Listo. El módulo quedará activo hasta reiniciar el teléfono." : AutoActivation.progress;
                if (isDestroyed() || isFinishing()) return;
                Toast.makeText(this,message,Toast.LENGTH_LONG).show();
                if (ok && hasWindowFocus()) finish();
            }));
            return;
        }
        if (!portOK(p)) { inline("Escribe solo el puerto de conexión, entre 1024 y 65535."); return; }
        if (working.getAndSet(true)) return;
        message="Conectando solo con este celular…";
        activate.setText("Conectando…");
        Context app=getApplicationContext();
        new Thread(() -> {
            boolean sent=false;
            try {
                LocalActivation.activate(app,Integer.parseInt(p));
                sent=true;
            } catch (Exception ignored) {}
            for (int i=0; i<35 && !CallAccess.ready();i++) SystemClock.sleep(120);
            if (CallAccess.ready()) prefs(app).edit().putInt("port",Integer.parseInt(p)).apply();
            message=CallAccess.ready() ? "Listo. El módulo quedará activo hasta reiniciar el teléfono."
                    : sent ? "El dispositivo no inició el módulo. Verifica tu versión de Android y WhatsApp."
                    : "Revisa el puerto de la pantalla principal y la depuración. Si el vínculo caducó, elimínalo y vuelve a vincular.";
            working.set(false);
            ui.post(() -> {
                if (!isDestroyed() && !isFinishing()) {
                    activate.setText("Activar módulo de WhatsApp");
                    Toast.makeText(this,message,Toast.LENGTH_LONG).show();
                    if (CallAccess.ready() && hasWindowFocus()) finish();
                }
            });
        },"ActivateLocal").start();
    }
    private void remove() {
        if (!idle()) return;
        new AlertDialog.Builder(this).setTitle("¿Eliminar el vínculo?")
                .setMessage("Se apagará el módulo y se borrará la clave privada. Tus audios se conservarán. Después, en Depuración inalámbrica, toca RecorderIntech → Olvidar.")
                .setNegativeButton("Cancelar",null)
                .setPositiveButton("Eliminar", (d,w) -> {
                    if (!idle()) return;
                    PairReply.cancel(this);
                    CallAccess.close(CallAccess.REVOKE);
                    try {
                        LocalActivation.forget();
                        prefs(this).edit().clear().apply();
                        revision++;
                        message="Clave eliminada. En Ajustes selecciona RecorderIntech → Olvidar y apaga la depuración inalámbrica.";
                        new AlertDialog.Builder(this).setTitle("Clave eliminada").setMessage(message)
                                .setPositiveButton("Abrir Ajustes",(a,b)->developers()).setNegativeButton("Cerrar",null).show();
                    } catch (Exception e) { inline("No se pudo borrar la clave. Vuelve a intentarlo con el teléfono desbloqueado."); }
                }).show();
    }
    private void developers() {
        try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
        catch (RuntimeException e) { instructions(); }
    }
    private void instructions() {
        new AlertDialog.Builder(this).setTitle("Opciones de desarrollador")
                .setMessage("En Ajustes → Acerca del teléfono, toca siete veces Número de compilación. En POCO o Xiaomi, toca Versión del SO. Android puede pedirte el PIN.\n\nBusca Opciones de desarrollador en Ajustes. En HyperOS suele estar dentro de Ajustes adicionales. Entra en Depuración inalámbrica y acepta solo una red de confianza.\n\nNunca envíes el código ni lo compartas por chat.")
                .setPositiveButton("Entendido",null).show();
    }
    private void help() {
        new AlertDialog.Builder(this).setTitle("Vinculación y pruebas")
                .setMessage("La pantalla principal muestra el puerto de conexión. La ventana del código muestra otro puerto temporal para vincular. Mantén esa ventana abierta mientras respondes.\n\nSi falla la notificación, abre Ajustes y Recorder Intech en pantalla dividida desde Recientes. Introduce el puerto y el código en los campos del paso 2.\n\nSi tu voz no se oye, revisa el micrófono y prueba sin auriculares. Si falta la otra voz, confirma que usas WhatsApp personal. La compatibilidad varía según el fabricante.")
                .setPositiveButton("Cerrar",null).show();
    }

    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private GradientDrawable shape(int color) {
        GradientDrawable d=new GradientDrawable(); d.setCornerRadius(dp(15)); d.setColor(color); return d;
    }
    private void put(LinearLayout parent,View child,int margin) {
        var lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(margin);parent.addView(child,lp);
    }
    private LinearLayout card() {
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(shape(CARD));box.setPadding(dp(15),dp(6),dp(15),dp(16));put(page,box,14);return box;
    }
    private TextView text(LinearLayout p,String s,int size,int color) {
        TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);
        if(size>=16)v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setLineSpacing(dp(2),1);put(p,v,9);return v;
    }
    private Button button(LinearLayout p,String s,boolean main,View.OnClickListener listener) {
        Button v=new Button(this);v.setText(s);v.setTextSize(15);v.setAllCaps(false);
        v.setTextColor(main?BG:GREEN);v.setBackground(shape(main?GREEN:EDGE));v.setMinHeight(dp(48));
        v.setPadding(dp(9),dp(9),dp(9),dp(9));v.setOnClickListener(listener);put(p,v,10);return v;
    }
    private EditText field(LinearLayout p,String hint,int limit,boolean secret) {
        EditText f=new EditText(this);f.setHint(hint);f.setTextSize(16);f.setTextColor(TEXT);f.setHintTextColor(MUTED);
        f.setInputType(InputType.TYPE_CLASS_NUMBER | (secret?InputType.TYPE_NUMBER_VARIATION_PASSWORD:0));
        f.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        f.setSaveEnabled(false);f.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        f.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        f.setMinHeight(dp(50));put(p,f,8);return f;
    }
}
