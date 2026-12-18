package com.grabadorinterno.app;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Test;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class CaptureStoreTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final List<Uri> files = new ArrayList<>();

    private Uri create() throws Exception {
        Uri uri = RecordingFiles.create(context, "Prueba de almacenamiento");
        files.add(uri);
        return uri;
    }

    private File file(Uri uri) { return new File(PrivateAudio.directory(context), uri.getLastPathSegment()); }

    @After public void cleanup() {
        for (Uri uri : files) {
            CaptureStore.interrupted(context, uri, true);
            context.getContentResolver().delete(uri, null, null);
        }
    }

    private void encode(Uri uri, boolean mono, boolean finish) throws Exception {
        try (AacFile encoder = new AacFile(new CaptureStore(context, uri, 300_000), 48000, mono)) {
            short[] samples = new short[1920];
            for (int i = 0; i < 90; i++) {
                for (int j = 0; j < 960; j++) {
                    samples[j*2] = (short)(4000*Math.sin((i*960+j)*0.09));
                    samples[j*2+1] = mono ? samples[j*2] : 0;
                }
                encoder.write(samples, 960);
            }
            if (finish) assertTrue(encoder.finish());
        }
    }

    @Test public void joinPreservesDurationAndChannels() throws Exception {
        for (boolean mono : new boolean[]{true,false}) {
            Uri uri = create();
            encode(uri, mono, true);
            CaptureStore.publish(context, uri);
            assertTrue(CaptureStore.playable(file(uri)));
            assertFalse(new File(file(uri).getPath() + ".chunks").exists());
            MediaExtractor e = new MediaExtractor();
            try {
                e.setDataSource(file(uri).getPath());
                MediaFormat fmt = e.getTrackFormat(0);
                assertEquals(mono ? 1 : 2, fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                assertEquals(1_800_000, fmt.getLong(MediaFormat.KEY_DURATION), 90_000);
                e.selectTrack(0);
                long previous = -1;
                do { assertTrue(e.getSampleTime() > previous); previous = e.getSampleTime(); } while (e.advance());
            } finally { e.release(); }
        }
    }

    @Test public void failedPublishKeepsAudioAndRecoveryIsIdempotent() throws Exception {
        Uri uri = create();
        encode(uri, true, true);
        CaptureStore.interrupted(context, uri, false);
        assertTrue(PrivateAudio.pending(file(uri)).exists());
        CaptureStore.recover(context);
        assertTrue(CaptureStore.playable(file(uri)));
        assertFalse(PrivateAudio.pending(file(uri)).exists());
        assertEquals(0, CaptureStore.recover(context).recovered());
    }

    @Test public void interruptedRecordingRestoresValidSegments() throws Exception {
        Uri uri = create();
        encode(uri, false, false);
        CaptureStore.interrupted(context, uri, false);
        CaptureStore.recover(context);
        assertTrue(CaptureStore.playable(file(uri)));
    }

    @Test public void activeFilesAndInvalidFilesAreNotPublished() throws Exception {
        Uri uri = create();
        encode(uri, true, true);
        CaptureStore.recover(context);
        assertFalse(file(uri).exists());
        Uri broken = create();
        try (var out = context.getContentResolver().openOutputStream(broken)) {
            out.write(new byte[]{1,2,3});
        }
        CaptureStore.interrupted(context, broken, false);
        CaptureStore.recover(context);
        assertFalse(file(broken).exists());
        assertTrue(PrivateAudio.pending(file(broken)).isFile());
    }

    @Test public void restoreM4aKeepsOriginalBytesAndChannels() throws Exception {
        var resolver = context.getContentResolver();
        Uri clip = create();
        encode(clip, false, true);
        CaptureStore.publish(context, clip);
        var output = new android.content.ContentValues();
        output.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "WhatsApp-ensayo.m4a");
        output.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "audio/mp4");
        output.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
        Uri exported = resolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, output);
        assertNotNull(exported);
        List<RecordingFiles.Entry> before = new ArrayList<>();
        PrivateAudio.append(context, before);
        try {
            try (var in = resolver.openInputStream(clip)) {
                AudioTransfer.copyAndCheck(context, in, exported);
            }
            assertEquals(1, AudioTransfer.restore(context, java.util.Collections.singletonList(exported)));
            List<RecordingFiles.Entry> after = new ArrayList<>();
            PrivateAudio.append(context, after);
            after.removeAll(before);
            assertEquals(1, after.size());
            Uri restored = after.get(0).uri();
            files.add(restored);
            assertNotEquals(clip, restored);
            assertTrue(after.get(0).name().contains("WhatsApp"));
            assertArrayEquals(java.nio.file.Files.readAllBytes(file(clip).toPath()),
                    java.nio.file.Files.readAllBytes(file(restored).toPath()));
        } finally {
            resolver.delete(exported, null, null);
        }
    }

    @Test public void recordingDoesNotRequestSystemSettingsPermission() throws Exception {
        var info = context.getPackageManager().getPackageInfo(context.getPackageName(),
                android.content.pm.PackageManager.GET_PERMISSIONS);
        assertFalse(java.util.Arrays.asList(info.requestedPermissions)
                .contains("android.permission.WRITE_SECURE_SETTINGS"));
    }

    @Test public void singleClipCanBeRecoveredWithoutJoining() throws Exception {
        Uri uri = create();
        try (AacFile file = new AacFile(new CaptureStore(context, uri), 48000, true)) {
            short[] silence = new short[1920];
            for (int i = 0; i < 40; i++) file.write(silence, 960);
            assertTrue(file.finish());
        }
        assertTrue(PrivateAudio.pending(file(uri)).isFile());
        CaptureStore.interrupted(context, uri, false);
        CaptureStore.recover(context);
        assertTrue(CaptureStore.playable(file(uri)));
    }
}
