package mg.datasolde

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.work.*
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)
    private var resumed by mutableStateOf(false)

    override fun onResume() { super.onResume(); checkPlan(); resumed = true; refresh++ }
    override fun onPause() { resumed = false; super.onPause() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        migrate()
        val wanted = mutableListOf(Manifest.permission.RECEIVE_SMS)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        startLiveIfEnabled()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("check", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES).build())
        setContent { AppTheme { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startLiveIfEnabled()
    }

    /** Anciennes clés/modèles xAI : on les retire, ils ne fonctionnent pas avec Groq. */
    private fun migrate() {
        val p = prefs()
        val e = p.edit()
        if (p.getString("key", "")!!.startsWith("xai-")) e.remove("key")
        if (p.getString("model", "")!!.startsWith("grok")) e.remove("model")
        e.apply()
    }

    @Composable
    private fun Screen() {
        val meter = remember { SpeedMeter() }
        val usage = remember { LiveUsage(this) }
        var plan by remember { mutableStateOf<PlanState?>(null) }
        var net by remember { mutableStateOf("") }
        var down by remember { mutableDoubleStateOf(0.0) }
        var up by remember { mutableDoubleStateOf(0.0) }
        var live by remember { mutableStateOf(prefs().getBoolean("live", true)) }

        var apiKey by remember { mutableStateOf(prefs().getString("key", "")!!) }
        var model by remember { mutableStateOf(model()) }
        var size by remember { mutableStateOf("") }
        var days by remember { mutableStateOf("") }
        var fix by remember { mutableStateOf("") }

        // Rafraîchissement chaque seconde, uniquement quand l'appli est visible
        LaunchedEffect(resumed, refresh) {
            if (!resumed) return@LaunchedEffect
            meter.reset()
            while (true) {
                meter.sample()
                down = meter.down
                up = meter.up
                plan = usage.state()
                net = this@MainActivity.networkLabel()
                delay(1000)
            }
        }

        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("DataSolde", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)

            PlanCard(plan) { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }

            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Connexion", style = MaterialTheme.typography.titleMedium)
                        AssistChip(onClick = {}, label = { Text(net.ifBlank { "…" }) })
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("↓ Réception", style = MaterialTheme.typography.labelMedium)
                            Text(fmtSpeed(down), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("↑ Envoi", style = MaterialTheme.typography.labelMedium)
                            Text(fmtSpeed(up), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Notification en temps réel")
                            Text("Restant, débit et consommation", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = live, onCheckedChange = { live = it; setLive(it) })
                    }
                }
            }

            Section("Ajouter un forfait") {
                OutlinedTextField(value = size, onValueChange = { size = it }, label = { Text("Volume en Mo") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = days, onValueChange = { days = it }, label = { Text("Validité en jours") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    val mb = size.toLongOrNull() ?: return@Button
                    val now = System.currentTimeMillis()
                    if (addPlan(mb, now, days.toLongOrNull()?.let { now + it * 86_400_000 } ?: 0)) {
                        size = ""; days = ""; refresh++
                    }
                }) { Text("Ajouter au restant") }
            }

            Section("Corriger le restant") {
                OutlinedTextField(value = fix, onValueChange = { fix = it }, label = { Text("Restant réel (Mo)") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    val mb = fix.toLongOrNull() ?: return@Button
                    setRemaining(mb)
                    fix = ""
                    refresh++
                }) { Text("Modifier") }
            }

            Section("Analyse des SMS (Groq)") {
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it; prefs().edit().putString("key", it.trim()).apply() },
                    label = { Text("Clé API Groq") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { Text("Commence par gsk_ — à créer sur console.groq.com") },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = model, onValueChange = { model = it; prefs().edit().putString("model", it.trim()).apply() },
                    label = { Text("Modèle") }, singleLine = true,
                    supportingText = { Text("Par défaut : $DEFAULT_MODEL") },
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun PlanCard(s: PlanState?, onUsageAccess: () -> Unit) {
    ElevatedCard(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Données restantes", style = MaterialTheme.typography.titleMedium)
            val used = s?.usedB
            when {
                s == null -> Text("Chargement…")
                used == null -> {
                    Text("Active l'accès aux données d'utilisation pour suivre ta consommation.")
                    Button(onClick = onUsageAccess) { Text("Accès aux données d'utilisation") }
                }
                s.totalMb <= 0 -> Text("Aucun forfait enregistré. Il sera ajouté automatiquement à la réception du SMS de ton opérateur, ou ajoute-le à la main ci-dessous.")
                else -> {
                    val frac = s.fraction
                    val color = when {
                        frac >= 0.9f -> MaterialTheme.colorScheme.error
                        frac >= 0.75f -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Text(fmtBytes(s.leftB), style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth().height(12.dp),
                        color = color,
                        trackColor = MaterialTheme.colorScheme.surface,
                        strokeCap = StrokeCap.Round,
                    )
                    Text("${fmtBytes(used)} consommés sur ${s.totalMb} Mo (${(frac * 100).toInt()} %)")
                    expiryText(s)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
