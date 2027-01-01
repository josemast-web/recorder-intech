package com.grabadorinterno.app;

import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class RecoverySafetyR02Test {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void checksRequiredSpaceBeforeCombining() {
        assertFalse(CaptureStore.fits(0, 1));
        assertFalse(CaptureStore.fits(1048576, 1));
        assertTrue(CaptureStore.fits(1048577, 1));
        assertFalse(CaptureStore.fits(3000000, 2100000));
        assertTrue(CaptureStore.fits(3000000, 1500000));
    }

    @Test public void comparesContentWithoutChangingOriginal() throws Exception {
        File incoming = folder.newFile("new.m4a.part");
        File original = folder.newFile("first.m4a");
        byte[] sample = {1, 4, 7, 0, 12};
        Files.write(incoming.toPath(), sample);
        Files.write(original.toPath(), new byte[]{1, 4, 7, 0, 11});
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(sample);
        assertFalse(AudioTransfer.duplicate(folder.getRoot(), incoming, digest));
        Files.write(original.toPath(), sample);
        assertTrue(AudioTransfer.duplicate(folder.getRoot(), incoming, digest));
        assertArrayEquals(sample, Files.readAllBytes(original.toPath()));
        assertTrue(incoming.exists());
    }
}
