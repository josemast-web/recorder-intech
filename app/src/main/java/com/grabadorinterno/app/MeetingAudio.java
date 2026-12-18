package com.grabadorinterno.app;

import java.io.IOException;

/** Bounded look-ahead for speech. At 48 kHz each block is 20 ms. */
final class MeetingAudio {
    private static final int FRAMES = 960;
    private static final int MARGIN = 5;
    private static final int LONG_PAUSE = 28;
    private final short[][] queue = new short[LONG_PAUSE][FRAMES * 2];
    private final AacFile encoder;
    private final boolean shorten;
    private int pending;
    private int head;
    private int filled;
    private boolean shortening;
    private float gain = 1f;

    MeetingAudio(AacFile encoder, boolean shorten) {
        this.encoder = encoder;
        this.shorten = shorten;
    }

    void write(short[] stereo, int frames) throws IOException {
        int offset = 0;
        while (offset < frames) {
            short[] block = queue[(head + pending) % LONG_PAUSE];
            int count = Math.min(frames - offset, FRAMES - filled);
            System.arraycopy(stereo, offset * 2, block, filled * 2, count * 2);
            offset += count;
            filled += count;
            if (filled == FRAMES) {
                process(block, filled);
                filled = 0;
            }
        }
    }

    void finish() throws IOException {
        if (filled != 0) process(queue[(head + pending) % LONG_PAUSE], filled);
        flush();
    }

    private void process(short[] block, int frames) throws IOException {
        double energy = 0;
        int peak = 0;
        for (int i = 0; i < frames; i++) {
            int sample = (block[2 * i] + block[2 * i + 1]) / 2;
            energy += (double) sample * sample;
            peak = Math.max(peak, Math.abs(sample));
        }
        double rms = Math.sqrt(energy / frames);
        if (shorten && rms < 150 && peak < 1200 && frames == FRAMES) {
            pending++;
            if (pending == LONG_PAUSE) {
                for (int i = 0; i < MARGIN; i++) emitQuiet();
                shortening = true;
            }
            // Preserve the final 100 ms so that soft onsets survive the cut.
            if (shortening && pending > MARGIN) {
                head = (head + pending - MARGIN) % LONG_PAUSE;
                pending = MARGIN;
            }
            return;
        }
        flush();
        // Level the mono mix slowly, with a fast peak ceiling and at most 12 dB of lift.
        float target = (float) Math.min(4, 3800 / Math.max(1, rms));
        float ceiling = 30000f / Math.max(1, peak);
        float next = Math.min(ceiling, gain + (target - gain) * (target < gain ? 0.28f : 0.055f));
        float initial = Math.min(gain, ceiling);
        for (int i = 0; i < frames; i++) {
            float scale = initial + (next - initial) * (i + 1) / frames;
            int sample = (block[2 * i] + block[2 * i + 1]) / 2;
            block[2 * i] = block[2 * i + 1] = (short) Math.round(sample * scale);
        }
        gain = next;
        encoder.write(block, frames);
    }

    private void flush() throws IOException {
        while (pending > 0) emitQuiet();
        shortening = false;
    }

    private void emitQuiet() throws IOException {
        encoder.write(queue[head], FRAMES);
        head = (head + 1) % LONG_PAUSE;
        pending--;
    }
}
