package com.grabadorinterno.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

// Modulo de WhatsApp iniciado por la depuracion inalambrica local. Permanece activo hasta reiniciar
// el telefono o pulsar Desactivar modulo; ya no caduca por inactividad ni al terminar una grabacion.
@android.annotation.TargetApi(34)
public final class WhatsAppSession extends Binder {
    private static final int BLOCK = 960;
    private final Context context;
    private final int recorderUid, whatsappUid;
    private final AudioManager audio;
    private final short[] far = new short[BLOCK * 2], near = new short[BLOCK];
    private final ByteBuffer data = ByteBuffer.allocate(BLOCK * 4).order(ByteOrder.LITTLE_ENDIAN);
    private Object policy;
    private AudioRecord incoming, microphone;
    private volatile long lastRequest = SystemClock.elapsedRealtime();
    private volatile boolean revoked;
    private long lastCheck;
    private boolean hadCall;
    private boolean micUnavailable;

    public static void main(String[] args) throws Exception {
        if (Process.myUid() != 2000 || android.os.Build.VERSION.SDK_INT < 34) throw new SecurityException();
        Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object runtime = thread.getMethod("systemMain").invoke(null);
        Context system = (Context)thread.getMethod("getSystemContext").invoke(runtime);
        Context shell = new android.content.ContextWrapper(system.createPackageContext("com.android.shell", 0)) {
            private final android.content.AttributionSource attribution =
                    new android.content.AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build();
            @Override public android.content.AttributionSource getAttributionSource() { return attribution; }
            @Override public String getOpPackageName() { return "com.android.shell"; }
            @Override public Context getApplicationContext() { return this; }
        };
        // AudioPolicy obtains the process application for attribution, independently of its builder.
        var application = android.app.Instrumentation.newApplication(android.app.Application.class, shell);
        var initial = thread.getDeclaredField("mInitialApplication");
        initial.setAccessible(true);
        initial.set(runtime, application);
        WhatsAppSession module = new WhatsAppSession(shell);
        Bundle params = new Bundle();
        params.putBinder("session", module);
        Bundle result = register(params);
        if (result == null || result.getBinder("lifetime") == null) throw new IllegalStateException("Ya activo o rechazado");
        result.getBinder("lifetime").linkToDeath(() -> System.exit(0), 0);
        System.out.println("Recorder Intech · Módulo de WhatsApp activo.");
        new Thread(() -> {
            while (!module.revoked) {
                if (SystemClock.elapsedRealtime() - module.lastRequest > 3_000) module.abandon();
                SystemClock.sleep(500);
            }
            System.exit(0);
        }, "Release").start();
        Looper.loop();
    }

    // Like Android's content command, identify the real ADB caller to the provider.
    private static Bundle register(Bundle params) throws Exception {
        Class<?> manager = Class.forName("android.app.IActivityManager");
        Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        String authority = CallAccess.URI.getAuthority();
        Binder token = new Binder();
        Object holder = manager.getMethod("getContentProviderExternal", String.class, int.class,
                IBinder.class, String.class).invoke(am, authority, 0, token, "Recorder Intech");
        if (holder == null) throw new IllegalStateException("Abre Recorder Intech primero");
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            var source = new android.content.AttributionSource.Builder(Process.myUid())
                    .setPackageName("com.android.shell").build();
            return (Bundle)Class.forName("android.content.IContentProvider").getMethod("call",
                    android.content.AttributionSource.class, String.class, String.class, String.class,
                    Bundle.class).invoke(provider, source, authority, CallAccess.TOKEN, null, params);
        } finally {
            manager.getMethod("removeContentProviderExternal", String.class, IBinder.class)
                    .invoke(am, authority, token);
        }
    }

    private WhatsAppSession(Context c) throws Exception {
        context = c;
        PackageManager pm = c.getPackageManager();
        if (pm.checkPermission("android.permission.CAPTURE_VOICE_COMMUNICATION_OUTPUT", "com.android.shell")
                != PackageManager.PERMISSION_GRANTED) throw new SecurityException("Android no permite la captura de voz");
        var own = pm.getApplicationInfo(CallAccess.APP, 0);
        if (!own.sourceDir.equals(System.getenv("CLASSPATH"))) throw new SecurityException("APK distinto");
        recorderUid = own.uid;
        whatsappUid = pm.getApplicationInfo(CallAccess.TARGET, 0).uid;
        String[] packages = pm.getPackagesForUid(whatsappUid);
        if (packages == null || packages.length != 1 || !CallAccess.TARGET.equals(packages[0])) throw new SecurityException();
        audio = c.getSystemService(AudioManager.class);
    }

    @Override protected synchronized boolean onTransact(int op, Parcel in, Parcel out, int flags) {
        if (getCallingUid() != recorderUid || revoked || out == null || op < 1 || op > 4) return false;
        in.enforceInterface(CallAccess.TOKEN);
        boolean useMic = in.readInt() != 0;
        long identity = clearCallingIdentity();
        lastRequest = SystemClock.elapsedRealtime();
        int result = 0;
        try {
            if (op == CallAccess.READ) result = collect(useMic);
            else {
                release();
                if (op != CallAccess.PAUSE) hadCall = false;
                if (op == CallAccess.REVOKE) revoked = true;
            }
        } catch (Exception error) {
            System.err.println("Audio: " + error.getClass().getSimpleName());
            release();
            result = -3;
        } finally {
            restoreCallingIdentity(identity);
        }
        out.writeNoException();
        out.writeInt(result);
        if (result > 0) out.writeByteArray(data.array());
        return true;
    }

    private synchronized void abandon() {
        if (SystemClock.elapsedRealtime() - lastRequest > 3000 && (incoming != null || microphone != null)) release();
    }

    private static int uid(Object config) throws Exception {
        return (int)config.getClass().getMethod("getClientUid").invoke(config);
    }

    private boolean whatsappActive() throws Exception {
        if (audio.getMode() != AudioManager.MODE_IN_COMMUNICATION) return false;
        boolean playing = false, recording = false;
        for (var p : audio.getActivePlaybackConfigurations()) {
            if (p.getAudioAttributes().getUsage() != AudioAttributes.USAGE_VOICE_COMMUNICATION) continue;
            if (!(boolean)p.getClass().getMethod("isActive").invoke(p)) continue;
            int source = uid(p);
            if (source != whatsappUid) return false;
            playing = true;
        }
        for (var r : audio.getActiveRecordingConfigurations()) {
            int source = uid(r);
            if (source == whatsappUid && !r.isClientSilenced()) recording = true;
            if (source != whatsappUid && source != Process.myUid() && !r.isClientSilenced()
                    && r.getClientAudioSource() == MediaRecorder.AudioSource.VOICE_COMMUNICATION) return false;
        }
        return playing && recording;
    }

    private int collect(boolean useMic) throws Exception {
        long now = SystemClock.elapsedRealtime();
        if (incoming == null || now - lastCheck >= 150) {
            lastCheck = now;
            if (!whatsappActive()) {
                release();
                return hadCall ? -2 : -1;
            }
            hadCall = true;
        }
        if (incoming == null) {
            incoming = openWhatsApp();
            incoming.startRecording();
            if (incoming.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException();
        }
        if (!useMic && microphone != null) {
            microphone.release();
            microphone = null;
        }
        if (!useMic) micUnavailable = false;
        if (useMic && microphone == null && !micUnavailable) {
            try {
                if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    throw new SecurityException("Micrófono no autorizado.");
                }
                microphone = new AudioRecord.Builder().setContext(context)
                        .setAudioSource(MediaRecorder.AudioSource.MIC).setPrivacySensitive(false)
                        .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO)).setBufferSizeInBytes(19200).build();
                microphone.startRecording();
            } catch (RuntimeException unavailable) {
                if (microphone != null) microphone.release();
                microphone = null;
                micUnavailable = true;
            }
        }
        int count = incoming.read(far, 0, far.length, AudioRecord.READ_NON_BLOCKING);
        if (count < 0) throw new IllegalStateException();
        if (count < 2) return 0;
        int frames = count / 2;
        int local = microphone == null ? 0 : microphone.read(near, 0, frames, AudioRecord.READ_NON_BLOCKING);
        data.clear();
        for (int i = 0; i < frames; i++) {
            data.putShort((short)((far[2*i] + far[2*i+1]) / 2));
            data.putShort(i < local ? near[i] : (short)0);
        }
        Arrays.fill(data.array(), frames*4, data.capacity(), (byte)0);
        return frames;
    }

    private static AudioFormat format(int channels) {
        return new AudioFormat.Builder().setSampleRate(48000).setChannelMask(channels)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
    }

    // Ask Android for a duplicate render limited to BOTH WhatsApp's UID and communication usage.
    // No fallback to a device-wide output if the OS rejects either restriction.
    private AudioRecord openWhatsApp() throws Exception {
        String base = "android.media.audiopolicy.";
        Class<?> rule = Class.forName(base + "AudioMixingRule");
        Class<?> mix = Class.forName(base + "AudioMix");
        Class<?> policyType = Class.forName(base + "AudioPolicy");
        Class<?> rb = Class.forName(rule.getName() + "$Builder");
        Object rules = rb.getConstructor().newInstance();
        rb.getMethod("setTargetMixRole", int.class).invoke(rules, rule.getField("MIX_ROLE_PLAYERS").getInt(null));
        var add = rb.getMethod("addMixRule", int.class, Object.class);
        add.invoke(rules, rule.getField("RULE_MATCH_UID").getInt(null), whatsappUid);
        add.invoke(rules, rule.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build());
        rb.getMethod("voiceCommunicationCaptureAllowed", boolean.class).invoke(rules, true);
        Class<?> mb = Class.forName(mix.getName() + "$Builder");
        Object builder = mb.getConstructor(rule).newInstance(rb.getMethod("build").invoke(rules));
        mb.getMethod("setFormat", AudioFormat.class).invoke(builder, format(AudioFormat.CHANNEL_OUT_STEREO));
        mb.getMethod("setRouteFlags", int.class).invoke(builder, mix.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null));
        Object restricted = mb.getMethod("build").invoke(builder);
        Class<?> pb = Class.forName(policyType.getName() + "$Builder");
        Object config = pb.getConstructor(Context.class).newInstance(context);
        pb.getMethod("addMix", mix).invoke(config, restricted);
        policy = pb.getMethod("build").invoke(config);
        var register = AudioManager.class.getDeclaredMethod("registerAudioPolicyStatic", policyType);
        register.setAccessible(true);
        if ((int)register.invoke(null, policy) != 0)
            throw new SecurityException();
        return (AudioRecord)policyType.getMethod("createAudioRecordSink", mix).invoke(policy, restricted);
    }

    private void release() {
        if (microphone != null) microphone.release();
        if (incoming != null) incoming.release();
        microphone = null;
        incoming = null;
        micUnavailable = false;
        if (policy != null) {
            try {
                var unregister = AudioManager.class.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", policy.getClass());
                unregister.setAccessible(true);
                unregister.invoke(null, policy);
            } catch (Exception e) {
                revoked = true;
            }
            policy = null;
        }
        Arrays.fill(data.array(), (byte)0);
        Arrays.fill(near, (short)0);
        Arrays.fill(far, (short)0);
    }
}
