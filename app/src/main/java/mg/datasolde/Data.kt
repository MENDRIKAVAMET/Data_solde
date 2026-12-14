package mg.datasolde

import android.app.*
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import java.text.DateFormat
import java.util.Date
import java.util.Locale

const val DEFAULT_MODEL = "llama-3.3-70b-versatile"
const val MIB = 1024L * 1024

fun Context.prefs() = getSharedPreferences("app", Context.MODE_PRIVATE)

/** Modèle Groq à utiliser (ignore d'anciens noms de modèles xAI). */
fun Context.model(): String {
    val m = prefs().getString("model", "")?.trim().orEmpty()
    return if (m.isBlank() || m.startsWith("grok")) DEFAULT_MODEL else m
}

fun fmtBytes(b: Long): String {
    val v = maxOf(0L, b)
    val l = Locale.getDefault()
    return when {
        v >= 1024L * MIB -> String.format(l, "%.2f Go", v / (1024.0 * MIB))
        v >= MIB -> String.format(l, "%.1f Mo", v / MIB.toDouble())
        v >= 1024 -> String.format(l, "%.0f Ko", v / 1024.0)
        else -> "$v o"
    }
}

fun fmtSpeed(bytesPerSec: Double): String = fmtBytes(bytesPerSec.toLong()) + "/s"

fun expiryText(s: PlanState): String? {
    if (s.expiry <= 0) return null
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.expiry))
    if (s.expired) return "Expiré le $date"
    val days = (s.expiry - System.currentTimeMillis()) / 86_400_000
    return "Expire le $date (dans $days j)"
}

fun Context.setLive(on: Boolean) {
    prefs().edit().putBoolean("live", on).apply()
    if (on) startLiveIfEnabled() else stopService(Intent(this, LiveService::class.java))
}

fun Context.startLiveIfEnabled() {
    if (!prefs().getBoolean("live", true)) return
    try { startForegroundService(Intent(this, LiveService::class.java)) } catch (e: Exception) { }
}

private fun Context.store(totalMb: Long, start: Long, expiry: Long) =
    prefs().edit().putLong("total", totalMb).putLong("start", start)
        .putLong("expiry", expiry).putBoolean("a75", false).apply()

/** Restant à l'instant donné ; 0 si expiré, null sans accès aux données d'utilisation. */
fun Context.remainingMb(at: Long = System.currentTimeMillis()): Long? {
    val p = prefs()
    val total = p.getLong("total", 0)
    val expiry = p.getLong("expiry", 0)
    if (total <= 0 || (expiry > 0 && at > expiry)) return 0
    val used = usedMb(p.getLong("start", at), at) ?: return null
    return maxOf(0, total - used)
}

/** Ajoute un achat au restant. Retourne false si le restant est illisible. */
fun Context.addPlan(mb: Long, time: Long, expiry: Long): Boolean {
    val left = remainingMb(time) ?: return false
    val old = if (left > 0) prefs().getLong("expiry", 0) else 0L
    store(left + mb, time, maxOf(old, expiry))
    return true
}

/** Correction manuelle du restant, sans toucher à la date d'expiration (sauf si dépassée). */
fun Context.setRemaining(mb: Long) {
    val now = System.currentTimeMillis()
    val expiry = prefs().getLong("expiry", 0)
    store(mb, now, if (expiry > now) expiry else 0)
}

/** Octets consommés depuis start, ou null sans l'accès aux données d'utilisation. */
@Suppress("DEPRECATION")
fun Context.usedBytes(start: Long, end: Long = System.currentTimeMillis()): Long? = try {
    val stats = getSystemService(NetworkStatsManager::class.java)
    val b = stats.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, start, end)
    b.rxBytes + b.txBytes
} catch (e: Exception) { null }

/** Mo consommés depuis start, ou null sans l'accès aux données d'utilisation. */
fun Context.usedMb(start: Long, end: Long = System.currentTimeMillis()): Long? =
    usedBytes(start, end)?.let { it / MIB }

fun Context.notify(title: String, text: String) {
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("data", "Forfait", NotificationManager.IMPORTANCE_HIGH))
    nm.notify(title.hashCode(), Notification.Builder(this, "data")
        .setSmallIcon(android.R.drawable.stat_sys_warning)
        .setContentTitle(title).setContentText(text).build())
}

fun Context.checkPlan() {
    val p = prefs()
    val total = p.getLong("total", 0)
    val expiry = p.getLong("expiry", 0)
    if (total <= 0 || p.getBoolean("a75", false)) return
    if (expiry > 0 && System.currentTimeMillis() > expiry) return
    val used = usedMb(p.getLong("start", 0)) ?: return
    if (used * 100 >= total * 75) {
        notify("75 % du forfait consommé", "Il reste environ ${maxOf(0, total - used)} Mo")
        p.edit().putBoolean("a75", true).apply()
    }
}
