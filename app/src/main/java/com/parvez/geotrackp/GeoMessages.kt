package com.parvez.geotrackp

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class GeoMessages : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        FirebaseAuth.getInstance().currentUser?.let { CloudAccount.registerToken(this, it, token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (message.data["recipient"] != uid || message.data["type"] != "sos") return
        val at = message.data["at"]?.toLongOrNull() ?: return
        if (System.currentTimeMillis() - at !in -10000L..120000L) return
        val accepted = getSharedPreferences("live_location", MODE_PRIVATE)
            .getStringSet("viewers:$uid", emptySet()).orEmpty()
        val owner = message.data["owner"] ?: return
        if (owner !in accepted) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = "sos_alerts"
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channel, "GeoTrack-P SOS", NotificationManager.IMPORTANCE_HIGH))
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel)
            else Notification.Builder(this).setPriority(Notification.PRIORITY_HIGH)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(owner.hashCode(), builder
            .setContentTitle("GeoTrack-P SOS")
            .setContentText("A person you agreed to view sent an SOS.")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}
