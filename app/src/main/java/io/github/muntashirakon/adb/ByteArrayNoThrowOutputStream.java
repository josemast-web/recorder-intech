// SPDX-License-Identifier: GPL-3.0-or-later OR Apache-2.0

// Adapted for Recorder Intech 3.1: Android 14+, local-only pairing, platform-backed signatures.
package io.github.muntashirakon.adb;

import java.io.ByteArrayOutputStream;

class ByteArrayNoThrowOutputStream extends ByteArrayOutputStream {
    public ByteArrayNoThrowOutputStream() {
        super();
    }

    public ByteArrayNoThrowOutputStream(int size) {
        super(size);
    }

    @Override
    public void write(byte[] b) {
        write(b, 0, b.length);
    }

    @Override
    public void close() {
    }
}
