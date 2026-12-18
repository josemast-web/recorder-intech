package com.grabadorinterno.app;

/** Reloj monótono de tiempo activo. No depende de cuántas muestras entregue el dispositivo. */
final class CaptureClock {
    static final long TEST_MS = 10_000;
    static final long STALLED_MS = 1_000;
    static final long RETRY_MS = 3_000;
    private long lastTick;
    private long active;
    private boolean wasPaused;

    CaptureClock(long now) { lastTick = now; }

    long tick(long now, boolean paused) {
        if (!wasPaused) active += Math.max(0, now - lastTick);
        lastTick = now;
        wasPaused = paused;
        return active;
    }

    boolean expired(boolean test) { return test && active >= TEST_MS; }

    static final class Input {
        private int requested;
        private long nextAttempt;
        private long lastData;
        private boolean missing;

        boolean select(int id, long now) {
            if (requested == id) return false;
            requested = id;
            nextAttempt = now;
            lastData = now;
            missing = false;
            return true;
        }

        boolean canOpen(long now) { return requested != 0 && now >= nextAttempt; }
        void opened(long now) { lastData = now; }
        boolean stalled(long now) { return now - lastData >= STALLED_MS; }

        boolean failed(long now) {
            nextAttempt = now + RETRY_MS;
            boolean notify = !missing;
            missing = true;
            return notify;
        }

        boolean received(long now) {
            lastData = now;
            boolean notify = missing;
            missing = false;
            return notify;
        }
    }
}
