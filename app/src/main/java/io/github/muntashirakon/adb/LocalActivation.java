package io.github.muntashirakon.adb;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import javax.security.auth.x500.X500Principal;

/** Transporte solo de este dispositivo (127.0.0.1). Sin DNS, sin descubrimiento en la red local. */
public final class LocalActivation {
    private static final String ALIAS = "intech.local.pairing.v1";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ID = "RecorderIntech";
    private LocalActivation() {}

    private static KeyStore store() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        return ks;
    }

    public static boolean hasKey() throws Exception { return store().containsAlias(ALIAS); }
    public static void forget() throws Exception { store().deleteEntry(ALIAS); }

    private static KeyPair identity(boolean create) throws Exception {
        KeyStore ks = store();
        if (!ks.containsAlias(ALIAS)) {
            if (!create) throw new IOException("Sin clave");
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEYSTORE);
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setCertificateSubject(new X500Principal("CN=" + ID))
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PSS, KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .build());
            generator.generateKeyPair();
        }
        return new KeyPair((PrivateKey) ks.getKey(ALIAS, null), ks.getCertificate(ALIAS));
    }

    static Socket openLocal(int port) throws IOException {
        if (port < 1024 || port > 65535) throw new IOException("Puerto inválido");
        Socket s = new Socket(java.net.Proxy.NO_PROXY);
        try {
            s.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}), port), 2500);
            s.setSoTimeout(9000);
            return s;
        } catch (IOException error) {
            s.close();
            throw error;
        }
    }

    public static void pair(int port, byte[] code) throws Exception {
        try {
            if (code.length != 6) throw new IllegalArgumentException();
            for (byte b : code) if (b < '0' || b > '9') throw new IllegalArgumentException();
            try (PairingConnectionCtx pairing = new PairingConnectionCtx(port, code, identity(true), ID)) {
                pairing.start();
            }
        } finally { Arrays.fill(code, (byte)0); }
    }

    public static void activate(Context context, int port, BooleanSupplier ready) throws Exception {
        String path = context.getApplicationInfo().sourceDir;
        if (!"com.grabadorinterno.app".equals(context.getPackageName())) throw new IOException("APK");
        KeyPair key = identity(false);
        try (Socket socket = openLocal(port)) {
            socket.setTcpNoDelay(true);
            send(socket.getOutputStream(), "CNXN", 0x01000001, 4096, "host::");
            if (!receive(socket.getInputStream()).equals("STLS")) throw new IOException("TLS requerido");
            send(socket.getOutputStream(), "STLS", 0x01000000, 0, null);
            TlsClientProtocol tls = new TlsClientProtocol(socket.getInputStream(), socket.getOutputStream());
            tls.connect(new PairingConnectionCtx.AdbTlsClient(new BcTlsCrypto(new SecureRandom()), key));
            if (!receive(tls.getInputStream()).equals("CNXN")) throw new IOException("Vinculación no válida");
            startModule(tls.getInputStream(), tls.getOutputStream(), path, ready, 6_000);
        }
    }

    static void startModule(InputStream in, OutputStream out, String path, BooleanSupplier ready,
                            long timeoutMs) throws IOException, InterruptedException, TimeoutException {
        if (!path.matches("/data/app/[a-zA-Z0-9_~.=/+-]+/base\\.apk")) throw new IOException("APK");
        // Si el shell sale justo después de lanzar el proceso, puede interrumpirlo antes
        // de que arranque. read mantiene la sesión abierta hasta la desconexión o su límite.
        send(out, "OPEN", 1, 0, "shell:CLASSPATH=" + path
                + " nohup app_process / com.grabadorinterno.app.WhatsAppSession </dev/null >/dev/null 2>&1 &"
                + " read -t 8 done");
        if (!receive(in).equals("OKAY")) throw new IOException("No autorizado");

        // OKAY confirma el canal ADB. Solo el registro de un Binder vivo confirma el módulo.
        long start = System.nanoTime();
        while (!ready.getAsBoolean()) {
            long remaining = timeoutMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            if (remaining <= 0) throw new TimeoutException("El módulo no confirmó el inicio");
            Thread.sleep(Math.min(50, remaining));
        }
    }

    /** Comprueba rapido si el puerto local es la depuracion inalambrica (responde STLS al saludo ADB). */
    public static boolean probe(int port) {
        try (Socket socket = openLocal(port)) {
            socket.setSoTimeout(1500);
            send(socket.getOutputStream(), "CNXN", 0x01000001, 4096, "host::");
            return receive(socket.getInputStream()).equals("STLS");
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Busca puertos abiertos solo en 127.0.0.1 (rango efimero de Android). No sale a la red. */
    public static java.util.List<Integer> scanLocal() {
        java.util.List<Integer> open = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        final int first = 32768, last = 60999, workers = 24;
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger(first);
        Thread[] threads = new Thread[workers];
        for (int t = 0; t < workers; t++) {
            threads[t] = new Thread(() -> {
                byte[] loopback = {127, 0, 0, 1};
                for (int port; (port = next.getAndIncrement()) <= last; ) {
                    try (Socket s = new Socket(java.net.Proxy.NO_PROXY)) {
                        s.connect(new InetSocketAddress(InetAddress.getByAddress(loopback), port), 120);
                        open.add(port);
                    } catch (IOException ignored) {}
                }
            }, "ScanLocal");
            threads[t].start();
        }
        for (Thread t : threads) {
            try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        java.util.List<Integer> adb = new java.util.ArrayList<>();
        for (int port : new java.util.ArrayList<>(open)) if (probe(port)) adb.add(port);
        return adb;
    }

    private static void send(OutputStream out, String op, int first, int second, String body) throws IOException {
        byte[] data = body == null ? new byte[0] : (body + "\0").getBytes(StandardCharsets.US_ASCII);
        int sum = 0;
        for (byte b : data) sum += b & 255;
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.put(op.getBytes(StandardCharsets.US_ASCII)).putInt(first).putInt(second).putInt(data.length)
                .putInt(sum).putInt(~header.getInt(0));
        out.write(header.array());
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static String receive(java.io.InputStream input) throws IOException {
        DataInputStream stream = new DataInputStream(input);
        byte[] raw = new byte[24];
        stream.readFully(raw);
        ByteBuffer header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int count = header.getInt(12);
        if (header.getInt(20) != ~header.getInt(0) || count < 0 || count > 65536)
            throw new IOException("Respuesta inválida");
        if (count > 0) stream.readFully(new byte[count]);
        return new String(raw, 0, 4, StandardCharsets.US_ASCII);
    }
}
