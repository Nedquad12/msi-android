package com.membahassahamindonesia.android

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Penerima push notification real-time Firebase Cloud Messaging (FCM)
 * untuk Signal AI (Entry, TP, CL) dan Price Alert semua asset — bekerja bahkan saat aplikasi ditutup.
 */
class MsiFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        NotificationHelper.registerFcmToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val title = data["title"] ?: message.notification?.title ?: "MSI"
        val body = data["body"] ?: message.notification?.body ?: ""
        val url = data["url"] ?: "/signal"
        val channelId = data["channelId"] ?: NotificationHelper.CHANNEL_SIGNALS
        val tag = data["tag"] ?: ""

        NotificationHelper.show(
            context = applicationContext,
            title = title,
            body = body,
            url = url,
            channelId = channelId,
            tag = tag
        )
    }
}
