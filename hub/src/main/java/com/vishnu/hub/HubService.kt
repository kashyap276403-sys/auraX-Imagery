package com.vishnu.hub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.vishnu.hubproto.GuardMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

/** Room Hub ki foreground service: server + remote loops + guard. Notification Android ke niyam se zaroori hai. */
class HubService : LifecycleService(), SensorEventListener {
    companion object {
        @Volatile var core: HubCore? = null
        private const val CH = "hub"

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, HubService::class.java))
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, HubService::class.java)) }
    }

    private var http: HubHttp? = null
    private var voice: HubVoice? = null
    private var remoteJobs = mutableListOf<Job>()
    private var wake: PowerManager.WakeLock? = null
    private var sensors: SensorManager? = null
    private var armedAt = 0L
    private var lastAlert = 0L
    private var shakes = 0

    private var wifi: android.net.wifi.WifiManager.WifiLock? = null
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { voice?.restart() }
    }

    private val power = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_POWER_DISCONNECTED) trigger("Charger nikala gaya")
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) nm.createNotificationChannel(NotificationChannel(CH, "Room Hub", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, HubActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle("Vishnu Room Hub chalu hai")
            .setContentText("Commands sun raha hai").setOngoing(true).setContentIntent(open).build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        val micOk = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micOk && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            ServiceCompat.startForeground(this, 1, n, type)
        } catch (e: Exception) {
            stopSelf(); return
        }
        val c = HubCore(this, HubConfig(this))
        c.cam = Cam(this, this)
                c.onGuardChanged = { applyGuard(it) }
        c.onConfigChanged = { startRemote(); applyVoice() }
        core = c
        http = HubHttp(c).also { it.start() }
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vishnuhub:svc").apply { setReferenceCounted(false); acquire() }
        registerReceiver(power, IntentFilter(Intent.ACTION_POWER_DISCONNECTED))
        registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) })
        // Screen off par bhi Wi-Fi jaaga rahe (speech, Telegram, Firebase, switch URLs ke liye).
        try {
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
                .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "vishnuhub:wifi").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {}
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        startRemote()
        applyGuard(c.guard)
        applyVoice()
    }

    /** Settings mein "Awaaz se control" ON ho aur mic permission ho to sunna shuru; warna band. */
    private fun applyVoice() {
        val c = core ?: return
        val want = c.cfg.voice && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (want && voice == null) voice = HubVoice(this, c).also { it.start() }
        else if (!want) { voice?.stop(); voice = null }
        c.voiceState = { voice?.state ?: "band" }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    /** Recents se swipe karne par bhi service wapas aaye. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val pi = PendingIntent.getService(this, 7, Intent(this, HubService::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        (getSystemService(ALARM_SERVICE) as android.app.AlarmManager).set(android.app.AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 2_000L, pi)
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    private fun startRemote() {
        val c = core ?: return
        remoteJobs.forEach { it.cancel() }
        remoteJobs.clear()
        val r = Remote(c)
        if (c.telegram.configured()) remoteJobs += lifecycleScope.launch { r.telegramLoop(this) }
        if (c.cfg.firebase.isNotBlank()) {
            remoteJobs += lifecycleScope.launch { r.firebaseLoop(this) }
            remoteJobs += lifecycleScope.launch { r.statusLoop(this) }
        }
    }

    // ---- Guard: phone uthaya/hilaya gaya ya charger nikla ----

    private fun applyGuard(mode: String) {
        sensors?.unregisterListener(this)
        if (mode == GuardMode.OFF) return
        armedAt = System.currentTimeMillis() + 8_000L // 8 s grace: aap door ho jayein
        shakes = 0
        sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (System.currentTimeMillis() < armedAt) return
        val mag = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        if (abs(mag - SensorManager.GRAVITY_EARTH) > 2.5f) shakes++ else shakes = 0
        if (shakes >= 3) { shakes = 0; trigger("Hub ko hilaya/uthaya gaya") }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun trigger(reason: String) {
        val c = core ?: return
        val now = System.currentTimeMillis()
        if (c.guard == GuardMode.OFF || now - lastAlert < 60_000L) return
        lastAlert = now
        lifecycleScope.launch { c.intruderAlert(reason) }
    }

    override fun onDestroy() {
        remoteJobs.forEach { it.cancel() }
        voice?.stop(); voice = null
        sensors?.unregisterListener(this)
        try { unregisterReceiver(power) } catch (_: Exception) {}
        try { unregisterReceiver(screen) } catch (_: Exception) {}
        try { wifi?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        http?.stop()
        core?.shutdown(); core = null
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
