package mg.datasolde

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.work.*
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)

    override fun onResume() { super.onResume(); checkPlan(); refresh++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.POST_NOTIFICATIONS), 1)
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("check", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES).build())
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    @Composable
    private fun Screen() {
        var key by remember { mutableStateOf(prefs().getString("key", "")!!) }
        var model by remember { mutableStateOf(prefs().getString("model", "grok-4.7")!!) }
        var size by remember { mutableStateOf("") }
        var days by remember { mutableStateOf("") }
        var fix by remember { mutableStateOf("") }
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            key(refresh) {
                val p = prefs()
                val total = p.getLong("total", 0)
                val expiry = p.getLong("expiry", 0)
                val used = usedMb(p.getLong("start", System.currentTimeMillis()))
                val expired = expiry > 0 && System.currentTimeMillis() > expiry
                Text("Données restantes", style = MaterialTheme.typography.titleMedium)
                if (used == null) Text("Active l'accès aux données d'utilisation ci-dessous.")
                else if (total <= 0) Text("Aucun forfait enregistré.")
                else {
                    val left = if (expired) 0 else maxOf(0, total - used)
                    Text("$left Mo", style = MaterialTheme.typography.displayMedium)
                    LinearProgressIndicator(progress = { (used.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text("$used Mo utilisés sur $total Mo")
                    if (expiry > 0) Text((if (expired) "Expiré le " else "Expire le ") + DateFormat.getDateTimeInstance().format(Date(expiry)))
                }
            }
            Button(onClick = { refresh++ }) { Text("Actualiser") }
            OutlinedButton(onClick = { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) { Text("Accès aux données d'utilisation") }

            HorizontalDivider()
            Text("Ajout manuel d'un forfait")
            OutlinedTextField(size, { size = it }, label = { Text("Volume en Mo") })
            OutlinedTextField(days, { days = it }, label = { Text("Validité en jours") })
            Button(onClick = {
                val mb = size.toLongOrNull() ?: return@Button
                val now = System.currentTimeMillis()
                if (addPlan(mb, now, days.toLongOrNull()?.let { now + it * 86_400_000 } ?: 0)) { size = ""; days = ""; refresh++ }
            }) { Text("Ajouter au restant") }

            HorizontalDivider()
            OutlinedTextField(fix, { fix = it }, label = { Text("Corriger le restant (Mo)") })
            Button(onClick = {
                val mb = fix.toLongOrNull() ?: return@Button
                setRemaining(mb)
                fix = ""
                refresh++
            }) { Text("Modifier") }

            HorizontalDivider()
            OutlinedTextField(key, { key = it; prefs().edit().putString("key", it.trim()).apply() }, label = { Text("Clé API xAI") })
            OutlinedTextField(model, { model = it; prefs().edit().putString("model", it.trim()).apply() }, label = { Text("Modèle") })
        }
    }
}
