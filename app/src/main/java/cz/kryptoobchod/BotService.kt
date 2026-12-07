package cz.kryptoobchod

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Služba na popředí: bot běží i se zhasnutou obrazovkou nebo když aplikaci zavřeš.
 * V oznámení je vidět, že běží, a dá se tam zastavit.
 */
class BotService : Service() {

    companion object {
        const val ACTION_STOP = "cz.kryptoobchod.STOP_BOT"
        private const val CHANNEL_ID = "bot"
        private const val NOTIF_ID = 1
        private const val INTERVAL_MS = 30_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, BotService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BotService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification("Spouštím…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        if (job == null) {
            Bot.init(this)
            Bot.markStarted()
            Bot.running = true
            Bot.addLog("Bot spuštěn")
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KryptoObchod:bot").apply {
                setReferenceCounted(false)
                acquire()
            }
            job = scope.launch {
                while (isActive) {
                    Bot.tick(this@BotService)
                    updateNotification()
                    delay(INTERVAL_MS)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        Bot.running = false
        Bot.addLog("Bot zastaven")
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Obchodní bot", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun updateNotification() {
        val cfg = Bot.config
        val open = Bot.unrealizedPnl?.let { (if (it.signum() >= 0) "+" else "") + fmt(it) } ?: "–"
        val closed = (if (Bot.realizedPnl.signum() > 0) "+" else "") + fmt(Bot.realizedPnl)
        val text = "Pozice ${Bot.positions.size}/${cfg.maxPositions} · otevřené $open · uzavřené $closed ${cfg.quote} · " +
            "kontrola ${fmtTime(Bot.lastCheck)}"
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, BotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Bot obchoduje gainers")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .addAction(0, "Zastavit", stop)
            .build()
    }
}
