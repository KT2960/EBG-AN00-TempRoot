package com.kt2960.ebgtemproot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;

/** 前台服务：把提权流程放在通知栏后面跑，避免切后台被系统杀掉。 */
public class RootService extends Service {

    private static final String CHANNEL_ID = "root";
    private static final int NOTIF_ID = 43499;
    private static final String EXTRA_MAGISK = "magisk";
    private static final String EXTRA_FORCE = "force";
    private static final String EXTRA_LSPOSED = "lsposed";
    private static final String EXTRA_LSPOSED_REPAIR = "lsposed_repair";

    private PowerManager.WakeLock wakeLock;
    private Engine.Sink sink;

    static void startRun(Context ctx, boolean installMagisk, boolean force) {
        Intent i = new Intent(ctx, RootService.class)
                .putExtra(EXTRA_MAGISK, installMagisk)
                .putExtra(EXTRA_FORCE, force);
        ctx.startForegroundService(i);
    }

    static void startLsposed(Context ctx) {
        Intent i = new Intent(ctx, RootService.class)
                .putExtra(EXTRA_LSPOSED, true);
        ctx.startForegroundService(i);
    }

    static void startLsposedRepair(Context ctx) {
        Intent i = new Intent(ctx, RootService.class)
                .putExtra(EXTRA_LSPOSED_REPAIR, true);
        ctx.startForegroundService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, "临时 root", NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Engine.get().isRunning()) {
            // 已经在跑：保持现有前台通知/唤醒锁/sink，不 stopSelf（stopSelf 会触发 onDestroy release）
            startForeground(NOTIF_ID, notification(Engine.get().phase()));
            return START_NOT_STICKY;
        }
        startForeground(NOTIF_ID, notification("正在准备…"));

        PowerManager pm = getSystemService(PowerManager.class);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ebg:root");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire(20 * 60 * 1000L);

        boolean lsposedRepair = intent != null && intent.getBooleanExtra(EXTRA_LSPOSED_REPAIR, false);
        boolean lsposedOnly = intent != null && intent.getBooleanExtra(EXTRA_LSPOSED, false);
        boolean magisk = intent == null || intent.getBooleanExtra(EXTRA_MAGISK, true);
        boolean force = intent != null && intent.getBooleanExtra(EXTRA_FORCE, false);

        sink = new Engine.Sink() {
            @Override
            public void onLog(String line) {
            }

            @Override
            public void onPhase(String phase, boolean running) {
                if (wakeLock != null) {
                    wakeLock.acquire(20 * 60 * 1000L); // 非引用计数：再次 acquire 会重置超时
                }
                NotificationManager nm = getSystemService(NotificationManager.class);
                nm.notify(NOTIF_ID, notification(phase));
            }

            @Override
            public void onFinished(boolean ok, long runId) {
                // 只处理属于本次运行的回调；上一轮迟到的 onFinished 不能拆掉新运行的保活
                if (Engine.get().currentRunId() != runId) {
                    return;
                }
                release();
                stopSelf();
            }
        };
        Engine.get().attach(sink);
        boolean started = lsposedRepair ? Engine.get().startLsposedRepair(this)
                : lsposedOnly ? Engine.get().startLsposed(this)
                : Engine.get().start(this, magisk, force);
        if (!started) {
            release();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        release();
        super.onDestroy();
    }

    private void release() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
        if (sink != null) {
            Engine.get().detach(sink);
            sink = null;
        }
        stopForeground(true);
    }

    private Notification notification(String text) {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("EBG 临时 root")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
