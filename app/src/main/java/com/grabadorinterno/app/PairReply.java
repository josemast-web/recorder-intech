package com.grabadorinterno.app;

import android.app.*;
import android.content.*;
import android.os.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Android only accepts this one-shot reply during a user-initiated 3 minute window.
public final class PairReply extends BroadcastReceiver {
    private static final String CHANNEL = "intech_setup";
    private static final int ID = 912;
    private static String expected;
    private static long expires;
    private static PendingIntent action;

    static void cancel(Context c) {
        if (action != null) action.cancel();
        expected = null;
        action = null;
        c.getSystemService(NotificationManager.class).cancel(ID);
    }

    static boolean prepare(Context c) {
        cancel(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Vincular este celular", NotificationManager.IMPORTANCE_DEFAULT));
        if (!nm.areNotificationsEnabled() || nm.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE)
            return false;
        expected = UUID.randomUUID().toString();
        expires = SystemClock.elapsedRealtime() + 180000;
        action = PendingIntent.getBroadcast(c, 0, new Intent(c, PairReply.class).setAction(expected),
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        var reply = new RemoteInput.Builder("input").setLabel("Puerto y código de 6 dígitos").build();
        var button = new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(c, R.drawable.ic_notification),
                "Vincular", action).addRemoteInput(reply).setAllowGeneratedReplies(false);
        if (Build.VERSION.SDK_INT >= 31) button.setAuthenticationRequired(true);
        Notification n = new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Vincular Recorder Intech")
                .setContentText("Escribe el puerto y el código separados por un espacio.")
                .setStyle(new Notification.BigTextStyle().bigText("En la ventana de vinculación, mira el número después de los dos puntos. Escribe ese puerto, un espacio y el código de 6 dígitos."))
                .setVisibility(Notification.VISIBILITY_SECRET).setTimeoutAfter(180000)
                .setAllowSystemGeneratedContextualActions(false).addAction(button.build()).build();
        nm.notify(ID, n);
        return true;
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (expected == null || !expected.equals(intent.getAction())) return;
        cancel(context);
        if (SystemClock.elapsedRealtime() > expires || context.getSystemService(KeyguardManager.class).isDeviceLocked()) return;
        Bundle result = RemoteInput.getResultsFromIntent(intent);
        CharSequence input = result == null ? null : result.getCharSequence("input");
        if (input == null) return;
        Matcher m = Pattern.compile("([0-9]{4,5})\\s+([0-9]{6})").matcher(input.toString().trim());
        if (!m.matches() || !SetupActivity.portOK(m.group(1))) {
            SetupActivity.message = "Formato incorrecto. Prepara otra notificación y escribe el puerto, un espacio y el código de seis dígitos.";
            notifyResult(context, SetupActivity.message);
            return;
        }
        PendingResult pending = goAsync();
        SetupActivity.pair(context, Integer.parseInt(m.group(1)), m.group(2).getBytes(StandardCharsets.US_ASCII),
                () -> {
                    try { notifyResult(context, SetupActivity.message); }
                    finally { pending.finish(); }
                });
    }

    private static void notifyResult(Context context, String text) {
        PendingIntent open = PendingIntent.getActivity(context, 55,
                new Intent(context, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        context.getSystemService(NotificationManager.class).notify(ID, new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle("Recorder Intech")
                .setVisibility(Notification.VISIBILITY_SECRET).setContentText(text).setContentIntent(open)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setTimeoutAfter(60000).setAutoCancel(true).build());
    }
}
