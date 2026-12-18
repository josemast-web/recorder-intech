package com.grabadorinterno.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class CaptureClockTest {
    @Test public void deadlineDoesNotDependOnAudio() {
        CaptureClock clock = new CaptureClock(900);
        clock.tick(10_899, false);
        assertFalse(clock.expired(true));
        clock.tick(10_900, false);
        assertTrue(clock.expired(true));
        assertFalse(clock.expired(false));
    }

    @Test public void pauseDoesNotUseTestTime() {
        CaptureClock clock = new CaptureClock(0);
        clock.tick(2_500, true);
        clock.tick(50_000, true);
        assertEquals(2_500, clock.tick(80_000, false));
        clock.tick(87_499, false);
        assertFalse(clock.expired(true));
        clock.tick(87_500, false);
        assertTrue(clock.expired(true));
    }

    @Test public void manualAndAutomaticSourcesRetry() {
        for (int id : new int[]{42, -1}) {
            CaptureClock.Input in = new CaptureClock.Input();
            in.select(id, 0);
            assertTrue(in.canOpen(0));
            assertTrue(in.failed(2_000));
            assertFalse(in.select(id, 2_001));
            assertFalse(in.canOpen(4_999));
            assertTrue(in.canOpen(5_000));
            in.opened(5_000);
            assertTrue(in.received(5_010));
            assertFalse(in.received(5_030));
        }
    }

    @Test public void muteCancelsRetryAndNewSourceStartsImmediately() {
        CaptureClock.Input in = new CaptureClock.Input();
        in.select(42, 0);
        in.failed(500);
        in.select(0, 550);
        assertFalse(in.canOpen(20_000));
        in.select(7, 20_000);
        assertTrue(in.canOpen(20_000));
        assertFalse(in.received(20_020));
    }

    @Test public void silentBuffersStillCountAsInput() {
        CaptureClock.Input in = new CaptureClock.Input();
        in.select(7, 0);
        in.opened(0);
        for (int t = 0; t < 10_000; t += 20) {
            assertFalse(in.stalled(t));
            in.received(t);
        }
        assertTrue(in.stalled(10_980));
    }
}
