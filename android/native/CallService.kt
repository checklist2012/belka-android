package space.djparkour.belka

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class CallService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Звонок в фоне не должен усыпляться Doze: CPU не засыпает, пока идёт
        // голосовой канал (иначе Ygg-нода и медиа встают пакетами при выключенном
        // экране). Живём только пока есть звонок — сервис стартует из звонка
        // и останавливается при его завершении.
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Belka::call")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        runCatching {
            val wifi = getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            wifiLock = wifi?.createWifiLock(
                if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "Belka::call",
            )?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = intent?.getStringExtra("name") ?: "Belka"
        val microphone = intent?.getBooleanExtra("microphone", false) == true
        val projection = intent?.getBooleanExtra("projection", false) == true
        val camera = intent?.getBooleanExtra("camera", false) == true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("belka-call", L10n.t(R.string.belka_str_001), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, NativeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, "belka-call")
            .setSmallIcon(R.drawable.belka).setContentTitle(L10n.t(R.string.belka_fmt_034, name))
            .setContentText(L10n.t(R.string.belka_str_002)).setContentIntent(open)
            .setOngoing(true).setCategory(Notification.CATEGORY_CALL).build()
        if (Build.VERSION.SDK_INT >= 29) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if (microphone) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (projection) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            // Камера в фоне на Android 12+ разрешена только с этим типом FGS,
            // иначе кадры собеседнику просто перестают идти при сворачивании.
            if (camera && Build.VERSION.SDK_INT >= 30) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            startForeground(325, notification, types)
        } else startForeground(325, notification)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
