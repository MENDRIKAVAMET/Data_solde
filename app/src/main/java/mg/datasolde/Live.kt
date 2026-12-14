package mg.datasolde

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.*

/** Photo du forfait à un instant donné. usedB == null : accès aux données d'utilisation manquant. */
data class PlanState(
    val totalMb: Long,
    val usedB: Long?,
    val leftB: Long,
    val expiry: Long,
    val expired: Boolean,
) {
    val fraction: Float
        get() {
            val u = usedB ?: return 0f
            if (totalMb <= 0) return 0f
            return (u.toFloat() / (totalMb * MIB)).coerceIn(0f, 1f)
        }
}

/** Débit instantané (octets/s) lissé, tous réseaux confondus. */
class SpeedMeter {
    var down = 0.0
        private set
    var up = 0.0
        private set
    private var rx = 0L
    private var tx = 0L
    private var at = 0L

    init { reset() }

    fun reset() {
        rx = TrafficStats.getTotalRxBytes()
        tx = TrafficStats.getTotalTxBytes()
        at = SystemClock.elapsedRealtime()
        down = 0.0
        up = 0.0
    }

    fun sample() {
        val nrx = TrafficStats.getTotalRxBytes()
        val ntx = TrafficStats.getTotalTxBytes()
        val now = SystemClock.elapsedRealtime()
        val dt = (now - at) / 1000.0
        if (dt < 0.2) return
        if (nrx >= 0 && ntx >= 0 && rx >= 0 && tx >= 0) {
            down = 0.5 * down + 0.5 * (maxOf(0L, nrx - rx) / dt)
            up = 0.5 * up + 0.5 * (maxOf(0L, ntx - tx) / dt)
        }
        rx = nrx; tx = ntx; at = now
    }
}

/**
 * Consommation en quasi temps réel : base lue dans NetworkStats (rafraîchie toutes les 30 s)
 * + octets mobiles comptés en direct par TrafficStats depuis cette base.
 */
class LiveUsage(private val ctx: Context) {
    private var baseStart = -1L
    private var baseUsed = 0L
    private var baseMobile = 0L
    private var baseAt = 0L
    private var shown = 0L

    private fun liveUsed(start: Long): Long? {
        val now = SystemClock.elapsedRealtime()
        val mobile = maxOf(0L, TrafficStats.getMobileRxBytes()) + maxOf(0L, TrafficStats.getMobileTxBytes())
        if (start != baseStart || now - baseAt > 30_000 || mobile < baseMobile) {
            val u = ctx.usedBytes(start) ?: return null
            if (start != baseStart) shown = 0
            baseStart = start; baseUsed = u; baseMobile = mobile; baseAt = now
        }
        // Ne jamais reculer quand NetworkStats a du retard sur le compteur direct
        shown = maxOf(shown, baseUsed + (mobile - baseMobile))
        return shown
    }

    fun state(): PlanState {
        val p = ctx.prefs()
        val total = p.getLong("total", 0)
        val expiry = p.getLong("expiry", 0)
        val now = System.currentTimeMillis()
        val expired = expiry > 0 && now > expiry
        if (total <= 0) {
            // Pas de forfait : on vérifie seulement que l'accès aux données est accordé
            return PlanState(0, ctx.usedBytes(now - 60_000, now), 0, expiry, expired)
        }
        val used = liveUsed(p.getLong("start", now))
        val left = if (expired || used == null) 0L else maxOf(0L, total * MIB - used)
        return PlanState(total, used, left, expiry, expired)
    }
}

fun Context.networkLabel(): String {
    val cm = getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Hors ligne"
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Données mobiles"
        else -> "Autre réseau"
    }
}

class LiveService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var usage: LiveUsage
    private val speed = SpeedMeter()
    private var ticks = 0

    private val loop = object : Runnable {
        override fun run() {
            try { update() } catch (e: Exception) { }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        usage = LiveUsage(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Temps réel", NotificationManager.IMPORTANCE_LOW))
        val first = build("DataSolde", "Chargement…", null, -1)
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, first)
        thread = HandlerThread("live").also { it.start() }
        handler = Handler(thread.looper)
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(loop)
        thread.quit()
        super.onDestroy()
    }

    private fun update() {
        speed.sample()
        val s = usage.state()
        val used = s.usedB
        val spd = "↓ ${fmtSpeed(speed.down)}   ↑ ${fmtSpeed(speed.up)}"
        val net = networkLabel()
        val n = when {
            used == null -> build("Accès aux données requis", "Autorise l'accès aux données d'utilisation", null, -1)
            s.totalMb <= 0 -> build("Aucun forfait enregistré", "$spd · $net", null, -1)
            else -> {
                val pct = (s.fraction * 100).toInt()
                val big = "$spd\n$net\nConsommé : ${fmtBytes(used)} sur ${s.totalMb} Mo ($pct %)" +
                    (expiryText(s)?.let { "\n$it" } ?: "")
                build("Restant : ${fmtBytes(s.leftB)}", "$spd · $net", big, pct)
            }
        }
        getSystemService(NotificationManager::class.java).notify(ID, n)
        if (++ticks % 60 == 0) checkPlan()
    }

    private fun build(title: String, text: String, big: String?, pct: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
        if (big != null) b.setStyle(Notification.BigTextStyle().bigText(big))
        if (pct >= 0) b.setProgress(100, pct, false)
        return b.build()
    }

    companion object {
        private const val CHANNEL = "live"
        private const val ID = 42
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) context.startLiveIfEnabled()
    }
}
