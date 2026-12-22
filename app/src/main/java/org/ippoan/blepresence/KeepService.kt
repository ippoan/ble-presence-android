package org.ippoan.blepresence

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** 常駐の通知を出してプロセスを残す。OS に落とされたら作り直され、もう一度 arm する。 */
class KeepService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "試験の常駐", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, TrialActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("方法 ${Trial.method(this)} を試験中")
            .setContentIntent(open)
            .build()
        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) {
            Trial.log(this, "常駐にできない: $e")
            stopSelf()
            return START_NOT_STICKY
        }
        Trial.log(this, "常駐開始 ${if (intent == null) "(OS による作り直し)" else ""}")
        Trial.arm(this)
        return START_STICKY
    }

    private companion object {
        const val CHANNEL = "trial"
    }
}

/** 携帯の再起動・アプリの更新の後、アプリを開かなくても続くかを見る。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> Trial.apply(context, "携帯の再起動")
            Intent.ACTION_MY_PACKAGE_REPLACED -> Trial.apply(context, "アプリの更新")
        }
    }
}
