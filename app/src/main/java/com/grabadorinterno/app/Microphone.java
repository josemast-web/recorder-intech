package com.grabadorinterno.app;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;

final class Microphone implements AutoCloseable {
    private final AudioManager manager;
    private final int deviceId;
    private final long routeDeadline;
    private AudioRecord input;
    private boolean communicationRoute;
    private boolean legacySco;
    private int previousMode;
    private boolean changedMode;
    private boolean routeConfirmed;

    static List<AudioDeviceInfo> available(AudioManager manager) {
        List<AudioDeviceInfo> devices = new ArrayList<>();
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            switch (device.getType()) {
                case AudioDeviceInfo.TYPE_BUILTIN_MIC,
                     AudioDeviceInfo.TYPE_WIRED_HEADSET,
                     AudioDeviceInfo.TYPE_USB_HEADSET,
                     AudioDeviceInfo.TYPE_USB_DEVICE,
                     AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                     AudioDeviceInfo.TYPE_BLE_HEADSET -> devices.add(device);
                default -> { }
            }
        }
        return devices;
    }

    static String label(AudioDeviceInfo device) {
        return switch (device.getType()) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Micrófono del celular";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET ->
                    "Bluetooth · " + device.getProductName();
            case AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Auricular con cable";
            default -> "USB · " + device.getProductName();
        };
    }

    Microphone(Context context, int deviceId, int sampleRate) {
        this.deviceId = deviceId;
        manager = context.getSystemService(AudioManager.class);
        AudioDeviceInfo device = available(manager).stream()
                .filter(candidate -> candidate.getId() == deviceId)
                .findFirst().orElseThrow(() -> new IllegalStateException("Micrófono desconectado."));
        try {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) enableSco(device);
            int mask = AudioFormat.CHANNEL_IN_MONO;
            if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("Falta el permiso de micrófono.");
            }
            input = new AudioRecord.Builder()
                    .setAudioSource(device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
                            : MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(PcmCapture.format(sampleRate, mask))
                    .setBufferSizeInBytes(PcmCapture.bufferBytes(sampleRate, mask))
                    .build();
            if (!input.setPreferredDevice(device)) {
                throw new IllegalStateException("Android rechazó el micrófono seleccionado.");
            }
            input.startRecording();
            if (input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException("No se pudo iniciar el micrófono.");
            }
            routeDeadline = SystemClock.elapsedRealtime() + 4_000;
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    int read(short[] mono, int frames) {
        AudioDeviceInfo route = input.getRoutedDevice();
        boolean selected = route != null && route.getId() == deviceId;
        int count = input.read(mono, 0, frames, AudioRecord.READ_NON_BLOCKING);
        if (count < 0) throw new IllegalStateException("El micrófono dejó de responder.");
        if (selected) {
            routeConfirmed = true;
            return count;
        }
        if (routeConfirmed || SystemClock.elapsedRealtime() >= routeDeadline) {
            throw new IllegalStateException("Android no pudo usar el micrófono seleccionado.");
        }
        return 0;
    }

    private void enableSco(AudioDeviceInfo device) {
        previousMode = manager.getMode();
        if (previousMode == AudioManager.MODE_NORMAL) {
            manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            changedMode = true;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo output = null;
            for (AudioDeviceInfo candidate : manager.getAvailableCommunicationDevices()) {
                if (candidate.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        && (device.getAddress().equals(candidate.getAddress())
                        || device.getProductName().equals(candidate.getProductName()))) {
                    output = candidate;
                    break;
                }
            }
            communicationRoute = output != null && manager.setCommunicationDevice(output);
            if (!communicationRoute) {
                throw new IllegalStateException("Android no pudo activar el auricular Bluetooth.");
            }
        } else {
            manager.startBluetoothSco();
            legacySco = true;
        }
    }

    @Override
    public void close() {
        if (input != null) {
            input.release();
            input = null;
        }
        if (communicationRoute && Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice();
        if (legacySco) manager.stopBluetoothSco();
        if (changedMode && manager.getMode() == AudioManager.MODE_IN_COMMUNICATION) {
            manager.setMode(previousMode);
        }
    }
}
