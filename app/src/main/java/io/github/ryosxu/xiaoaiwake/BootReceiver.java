package io.github.ryosxu.xiaoaiwake;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

public class BootReceiver extends BroadcastReceiver {
    private static final String RESUME_CHANNEL_ID = "xiaoai_wake_resume";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Prefs.isEnabled(context) || !Prefs.isAutoStartBoot(context)) {
            return;
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            Intent svc = new Intent(context, WakeService.class);
            svc.setAction(WakeService.ACTION_START);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
        } catch (Throwable t) {
            Log.w(WakeService.TAG, "Boot startForegroundService blocked: " + t.getMessage());
            postResumeNotification(context);
        }
    }

    private void postResumeNotification(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(RESUME_CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                RESUME_CHANNEL_ID, "小爱唤醒开机恢复提示", NotificationManager.IMPORTANCE_DEFAULT
            );
            nm.createNotificationChannel(ch);
        }
        Intent openIntent = new Intent(context, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
            context, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(context, RESUME_CHANNEL_ID)
            : new Notification.Builder(context);
        Notification notif = nb
            .setContentTitle("点击恢复小爱免声纹唤醒")
            .setContentText("系统重启后限制后台启动麦克风，点击打开即可继续监听")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build();
        nm.notify(2, notif);
    }
}
