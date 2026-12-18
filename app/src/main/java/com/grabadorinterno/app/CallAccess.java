package com.grabadorinterno.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.io.IOException;

// ADB supplies a revocable Binder handle. The recorder never receives an ADB key or a command channel.
public final class CallAccess extends ContentProvider {
    static final String APP = "com.grabadorinterno.app";
    static final String TARGET = "com.whatsapp";
    static final String TOKEN = APP + ".WhatsAppV1";
    static final int READ = 1, PAUSE = 2, END = 3, REVOKE = 4;
    static final Uri URI = Uri.parse("content://" + APP + ".activation");
    private static volatile IBinder session;
    private static final Binder lifetime = new Binder();

    @Override public boolean onCreate() { return true; }
    @Override public synchronized Bundle call(String method, String arg, Bundle data) {
        if (Binder.getCallingUid() != 2000 || !TOKEN.equals(method) || data == null) throw new SecurityException();
        IBinder handle = data.getBinder("session");
        if (handle == null || ready()) return null;
        try {
            handle.linkToDeath(() -> { if (session == handle) session = null; }, 0);
        } catch (RemoteException gone) { return null; }
        session = handle;
        Bundle response = new Bundle();
        response.putBinder("lifetime", lifetime);
        return response;
    }
    static boolean ready() {
        IBinder current = session;
        return current != null && current.isBinderAlive();
    }
    static void close(int action) {
        try { read(action, false, null); } catch (IOException | RuntimeException ignored) {}
        if (action == REVOKE) session = null;
    }
    static int read(int action, boolean mic, byte[] buffer) throws IOException {
        IBinder target = session;
        if (target == null) throw new IOException("Activa el módulo en WhatsApp → Configurar.");
        Parcel request = Parcel.obtain(), response = Parcel.obtain();
        try {
            request.writeInterfaceToken(TOKEN);
            request.writeInt(mic ? 1 : 0);
            if (!target.transact(action, request, response, 0)) throw new IOException("Módulo incompatible.");
            response.readException();
            int size = response.readInt();
            if (size > 0 && buffer != null) response.readByteArray(buffer);
            return size;
        } catch (RemoteException failure) {
            throw new IOException("La autorización de WhatsApp terminó.", failure);
        } finally {
            request.recycle();
            response.recycle();
        }
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
}
