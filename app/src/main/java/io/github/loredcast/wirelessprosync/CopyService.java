package io.github.loredcast.wirelessprosync;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

/** Keeps the phone awake and the app alive while {@link Engine} copies. */
public final class CopyService extends Service {
    private static final String CHANNEL = "copy";
    private static final int ID = 1;

    private Engine engine;
    private PowerManager.WakeLock wake;
    private long lastUpdate;
    private final Runnable onChange = this::update;

    @Override
    public void onCreate() {
        engine = Engine.get(this);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Copying", NotificationManager.IMPORTANCE_LOW));
        wake = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WirelessProSync:copy");
        wake.acquire(6 * 3600_000L);
        engine.addListener(onChange);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        if (!engine.busy) stopSelf();
        return START_NOT_STICKY;
    }

    private void update() {
        long now = SystemClock.elapsedRealtime();
        if (!engine.busy || now - lastUpdate < 1000) return;
        lastUpdate = now;
        getSystemService(NotificationManager.class).notify(ID, notification());
    }

    private Notification notification() {
        int percent = engine.totalSize == 0 ? 0 : (int) (engine.totalDone * 100 / engine.totalSize);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle("Copying recordings")
                .setContentText(Format.speed(engine))
                .setProgress(100, percent, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    @Override
    public void onDestroy() {
        engine.removeListener(onChange);
        if (wake.isHeld()) wake.release();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
