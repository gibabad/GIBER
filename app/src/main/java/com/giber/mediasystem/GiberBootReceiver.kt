package com.giber.mediasystem

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

/** Never starts an Activity or a server from the background. */
class GiberBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!context.getSharedPreferences("giber_automation",Context.MODE_PRIVATE).getBoolean("boot_notice",false)) return
        if (!context.getSharedPreferences("giber_setup",Context.MODE_PRIVATE).getBoolean("complete",false)) return
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.areNotificationsEnabled()) return
        runCatching {
            val en = GiberAppearance.read(context).english
            val channel = "giber_boot"
            nm.createNotificationChannel(NotificationChannel(channel,if (en) "GIBER startup" else "Inicio de GIBER",NotificationManager.IMPORTANCE_DEFAULT))
            val open = Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val tap = PendingIntent.getActivity(context,800,open,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            nm.notify(800,Notification.Builder(context,channel).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(if (en) "GIBER ready to open" else "GIBER listo para abrir").setContentText(if (en) "Tap to open the local media system." else "Toca para abrir el sistema multimedia local.")
                .setContentIntent(tap).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
            Log.i("GiberLab","[AUTO] Boot notification posted")
        }.onFailure { Log.w("GiberLab","[AUTO] Boot notification failed: ${it.javaClass.simpleName}") }
    }
}
