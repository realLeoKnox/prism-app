package app.prism.mail

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * FCM receiver. Works once a real app/google-services.json is added and the
 * backend sends via FCM (device tokens are reported to POST /api/devices/register,
 * which the backend does not implement yet — registration failure is tolerated).
 */
class PrismFcmService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        val prefs = Prefs(applicationContext)
        prefs.fcmToken = token
        CoroutineScope(Dispatchers.IO).launch { Api(prefs).registerDevice(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val title = message.notification?.title ?: message.data["title"] ?: "PrismMail 新邮件"
        val body = message.notification?.body ?: message.data["body"]
            ?: message.data["subject"] ?: ""
        showNotification(title, body, message.data["mail_id"])
    }

    private fun showNotification(title: String, body: String, mailId: String?) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "新邮件", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (!mailId.isNullOrEmpty()) putExtra("mail_id", mailId)
        }
        val pending = PendingIntent.getActivity(
            this, mailId?.hashCode() ?: 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(title).setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true).setContentIntent(pending).build()
        nm.notify((mailId?.toIntOrNull() ?: System.currentTimeMillis().toInt()), notif)
    }

    companion object {
        const val CHANNEL = "prism_mail"

        /** Fetch current token (no-op/failure without google-services.json) and register it. */
        fun fetchAndRegister(context: Context) {
            try {
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        val token = task.result ?: return@addOnCompleteListener
                        val prefs = Prefs(context.applicationContext)
                        prefs.fcmToken = token
                        CoroutineScope(Dispatchers.IO).launch { Api(prefs).registerDevice(token) }
                    }
                }
            } catch (_: Exception) {
                // Firebase not configured (no google-services.json): push disabled, app unaffected.
            }
        }
    }
}
