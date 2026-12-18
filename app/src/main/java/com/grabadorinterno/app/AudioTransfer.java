package com.grabadorinterno.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/** Copias M4A sin recodificar. El usuario selecciona los documentos o la carpeta de destino. */
final class AudioTransfer {
    private AudioTransfer() {}

    static int export(Context context, Uri tree, List<RecordingFiles.Entry> clips) {
        var resolver = context.getContentResolver();
        Uri dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        int verified = 0;
        for (var clip : clips) {
            if (!PrivateAudio.owns(clip.uri())) continue;
            try {
                Uri dest = DocumentsContract.createDocument(resolver, dir, RecordingFiles.MIME, safeName(clip.name()));
                if (dest == null) continue;
                try (var input = resolver.openInputStream(clip.uri())) {
                    copyAndCheck(context, input, dest);
                }
                verified++;
            } catch (IOException | RuntimeException failure) {
                // Nunca borrar el original ni un documento externo al detectar un error.
            }
        }
        return verified;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static void copyAndCheck(Context c, InputStream in, Uri dest) throws IOException {
        byte[] digest;
        try (OutputStream out = c.getContentResolver().openOutputStream(dest, "w")) {
            if (out == null) throw new IOException("No se puede escribir la copia.");
            digest = transfer(in, out);
        }
        try (var check = c.getContentResolver().openInputStream(dest)) {
            if (!MessageDigest.isEqual(digest, transfer(check, null)))
                throw new IOException("Copia incompleta.");
        }
    }

    private static byte[] transfer(InputStream in, OutputStream out) throws IOException {
        if (in == null) throw new IOException("Archivo no disponible.");
        byte[] block = new byte[65536];
        MessageDigest hash = sha256();
        long bytes = 0;
        for (int n; (n = in.read(block)) >= 0;) {
            if (n == 0) continue;
            if (out != null) out.write(block, 0, n);
            hash.update(block, 0, n);
            bytes += n;
        }
        if (bytes == 0) throw new IOException("Archivo vacío.");
        return hash.digest();
    }

    private static String safeName(String title) {
        String name = title == null ? "" : title.replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_")
                .replaceFirst("(?i)\\.m4a$", "").trim();
        if (name.isEmpty()) name = "Audio";
        return name.substring(0, Math.min(90, name.length())) + ".m4a";
    }

    static int restore(Context c, List<Uri> selected) {
        var resolver = c.getContentResolver();
        int count = 0;
        for (Uri source : selected) {
            if (!"content".equals(source.getScheme()) || PrivateAudio.owns(source)) continue;
            Uri dest = null;
            boolean complete = false;
            try {
                String title = null;
                try (Cursor cur = resolver.query(source, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (cur != null && cur.moveToFirst()) title = cur.getString(0);
                }
                dest = PrivateAudio.create(c, safeName(title));
                byte[] digest;
                try (var in = resolver.openInputStream(source); var out = resolver.openOutputStream(dest, "w")) {
                    if (out == null) throw new IOException("Destino no disponible.");
                    digest = transfer(in, out);
                }
                File temp = PrivateAudio.pending(new File(PrivateAudio.directory(c), dest.getLastPathSegment()));
                if (!CaptureStore.playable(temp)) throw new IOException("Audio incompatible.");
                try (var check = new java.io.FileInputStream(temp)) {
                    if (!MessageDigest.isEqual(digest, transfer(check, null))) throw new IOException("Copia incompleta.");
                }
                RecordingFiles.publish(resolver, dest);
                complete = true;
                count++;
            } catch (IOException | RuntimeException failure) {
                // El archivo elegido pertenece al usuario y se mantiene intacto.
            } finally {
                if (dest != null && !complete) {
                    try { resolver.delete(dest, null, null); } catch (RuntimeException ignored) {}
                }
            }
        }
        return count;
    }
}
