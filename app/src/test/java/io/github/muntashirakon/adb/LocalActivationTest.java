package io.github.muntashirakon.adb;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class LocalActivationTest {
    private static final String APK = "/data/app/~~abc==/com.grabadorinterno.app-test==/base.apk";

    private static ByteArrayInputStream reply(String command) {
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.put(command.getBytes(StandardCharsets.US_ASCII)).putInt(2).putInt(1);
        header.putInt(20, ~header.getInt(0));
        return new ByteArrayInputStream(header.array());
    }

    @Test public void waitsForRegistrationWithoutWaitingForChannelClose() throws Exception {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        AtomicInteger checks = new AtomicInteger();
        LocalActivation.startModule(reply("OKAY"), sent, APK, () -> checks.incrementAndGet() == 3, 2_000);
        assertEquals(3, checks.get());
        byte[] frame = sent.toByteArray();
        String body = new String(frame, 24, frame.length - 25, StandardCharsets.US_ASCII);
        assertTrue(body.startsWith("shell:CLASSPATH=" + APK + " "));
        assertTrue(body.contains("com.grabadorinterno.app.WhatsAppSession"));
        assertTrue("El shell debe permanecer abierto durante el registro", body.contains("& read -t "));
    }

    @Test public void immediateRegistrationNeedsNoExtraDelay() throws Exception {
        LocalActivation.startModule(reply("OKAY"), new ByteArrayOutputStream(), APK, () -> true, 0);
    }

    @Test public void openChannelAloneIsNotSuccess() {
        assertThrows(TimeoutException.class, () -> LocalActivation.startModule(
                reply("OKAY"), new ByteArrayOutputStream(), APK, () -> false, 10));
    }

    @Test public void rejectedChannelDoesNotWaitForRegistration() {
        assertThrows(IOException.class, () -> LocalActivation.startModule(
                reply("CLSE"), new ByteArrayOutputStream(), APK,
                () -> { throw new AssertionError("No hay canal abierto"); }, 100));
    }

    @Test public void invalidPathIsRejectedBeforeSendingAnything() {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> LocalActivation.startModule(
                reply("OKAY"), sent, "/data/app/invalid path/base.apk", () -> true, 100));
        assertEquals(0, sent.size());
    }
}
