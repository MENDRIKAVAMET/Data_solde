package mg.datasolde

import android.app.*
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager

fun Context.prefs() = getSharedPreferences("app", Context.MODE_PRIVATE)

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

/** Mo consommés depuis start, ou null sans l'accès aux données d'utilisation. */
@Suppress("DEPRECATION")
fun Context.usedMb(start: Long, end: Long = System.currentTimeMillis()): Long? = try {
    val stats = getSystemService(NetworkStatsManager::class.java)
    val b = stats.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, start, end)
    (b.rxBytes + b.txBytes) / (1024 * 1024)
} catch (e: Exception) { null }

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
