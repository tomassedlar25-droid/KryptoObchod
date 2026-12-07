package cz.kryptoobchod

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.math.BigDecimal

@Composable
fun BotScreen(vm: MainViewModel) {
    val context = LocalContext.current
    Bot.init(context)

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        BotService.start(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            vm.refreshMarkets()
            delay(15_000)
        }
    }

    val cfg = Bot.config
    val gainers = if (Bot.running && Bot.gainers.isNotEmpty()) Bot.gainers
    else Bot.computeGainers(vm.tickers, vm.symbols, cfg)

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Bot – Gainers", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        // --- Stav a spuštění ---
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (Bot.running) "● Bot běží" else "○ Bot je zastavený",
                    color = if (Bot.running) BuyGreen else Color.Gray,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (Bot.lastCheck > 0) {
                    Text("Poslední kontrola: ${fmtTime(Bot.lastCheck)}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
                val pnl = Bot.realizedPnl
                Text(
                    "Uzavřené obchody celkem: ${if (pnl.signum() >= 0) "+" else ""}${fmt(pnl)} ${cfg.quote}",
                    color = if (pnl.signum() >= 0) BuyGreen else SellRed,
                )
                val open = Bot.unrealizedPnl
                if (open != null && Bot.positions.isNotEmpty()) {
                    Text(
                        "Otevřené pozice teď: ${if (open.signum() >= 0) "+" else ""}${fmt(open)} ${cfg.quote}",
                        color = if (open.signum() >= 0) BuyGreen else SellRed,
                    )
                }
                if (Bot.running) {
                    Button(
                        onClick = { BotService.stop(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = SellRed, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Zastavit bota") }
                } else {
                    Button(
                        onClick = {
                            when {
                                !vm.hasKeys -> vm.message = "Nejdřív zadej API klíče v Nastavení."
                                Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.POST_NOTIFICATIONS
                                ) != PackageManager.PERMISSION_GRANTED ->
                                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                else -> BotService.start(context)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BuyGreen, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Spustit bota") }
                }
                if (!isIgnoringBatteryOptimizations(context)) {
                    Text(
                        "Aby systém bota neuspal, vypni pro aplikaci optimalizaci baterie.",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                    )
                    TextButton(onClick = { requestIgnoreBattery(context) }) { Text("Vypnout optimalizaci baterie") }
                }
            }
        }

        // --- Pozice bota ---
        Text("Pozice bota (${Bot.positions.size}/${cfg.maxPositions})", style = MaterialTheme.typography.titleMedium)
        if (Bot.positions.isEmpty()) {
            Text("Bot teď nic nedrží.", color = Color.Gray)
        }
        Bot.positions.forEach { p ->
            val last = vm.tickers[p.symbol]?.last
            val pct = last?.let { Bot.pctChange(p.entryPrice, it) }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.base, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(
                            pct?.let { (if (it.signum() >= 0) "+" else "") + it.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + " %" } ?: "–",
                            color = if (pct == null) Color.Gray else if (pct.signum() >= 0) BuyGreen else SellRed,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        "Nákup ${fmt(p.entryPrice)} → teď ${fmt(last)} · vloženo ${fmt(p.cost)} ${p.quote}",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                    )
                    Text(
                        "Prodá při ${fmt(p.entryPrice.multiply(BigDecimal.ONE + cfg.takeProfitPct.movePointLeft(2)))} " +
                            "nebo ${fmt(p.entryPrice.multiply(BigDecimal.ONE - cfg.stopLossPct.movePointLeft(2)))}",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                    )
                    Text(
                        if (p.stopOrderId != null) "✔ Stop loss leží na burze @ ${fmt(p.stopPrice)}"
                        else "⚠ Stop loss na burze zatím není – hlídá jen telefon",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (p.stopOrderId != null) BuyGreen else SellRed,
                    )
                    Row {
                        TextButton(onClick = { vm.botSellNow(p) }, enabled = !vm.busy) { Text("Prodat hned", color = SellRed) }
                        TextButton(onClick = { vm.botForget(p) }, enabled = !vm.busy) { Text("Přestat hlídat", color = Color.Gray) }
                    }
                }
            }
        }

        HorizontalDivider(color = Color(0x22FFFFFF))

        // --- Aktuální gainers ---
        Text("Top gainers (${cfg.quote}, 24 h)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Bez stablecoinů a pákových tokenů, objem ≥ ${fmt(cfg.minVolume)} ${cfg.quote}.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )
        if (gainers.isEmpty()) {
            Text(
                if (vm.tickers.isEmpty()) "Načítám…"
                else "Žádné páry neodpovídají. Zkus v pravidlech jinou měnu (např. USDC nebo EUR).",
                color = Color.Gray,
            )
        }
        gainers.forEachIndexed { i, t ->
            val held = Bot.positions.any { it.symbol == t.symbol }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}.", color = Color.Gray, modifier = Modifier.width(28.dp))
                Text(
                    t.symbol.substringBefore("-") + if (held) "  (drží)" else "",
                    fontWeight = if (held) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.weight(1f),
                )
                Text(fmtPct(t.changeRate), color = BuyGreen)
            }
        }

        HorizontalDivider(color = Color(0x22FFFFFF))

        // --- Pravidla ---
        RulesEditor(cfg, enabled = !Bot.running, onSave = { Bot.updateConfig(context, it) }, onError = { vm.message = it })

        HorizontalDivider(color = Color(0x22FFFFFF))

        // --- Deník ---
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Deník bota", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { shareText(context, "Deník bota", Bot.logText()) }, enabled = Bot.log.isNotEmpty()) {
                Text("Sdílet")
            }
        }
        if (Bot.log.isEmpty()) Text("Zatím prázdný.", color = Color.Gray)
        Bot.log.take(40).forEach { e ->
            Row {
                Text(fmtTime(e.time), style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.width(90.dp))
                Text(
                    e.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        e.text.startsWith("KOUPENO") -> BuyGreen
                        e.text.startsWith("PRODÁNO") -> MaterialTheme.colorScheme.primary
                        e.text.startsWith("Chyba") -> SellRed
                        else -> Color.LightGray
                    },
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun RulesEditor(cfg: BotConfig, enabled: Boolean, onSave: (BotConfig) -> Unit, onError: (String) -> Unit) {
    var quote by rememberSaveable(cfg) { mutableStateOf(cfg.quote) }
    var amount by rememberSaveable(cfg) { mutableStateOf(cfg.amount.plain()) }
    var tp by rememberSaveable(cfg) { mutableStateOf(cfg.takeProfitPct.plain()) }
    var sl by rememberSaveable(cfg) { mutableStateOf(cfg.stopLossPct.plain()) }
    var maxPos by rememberSaveable(cfg) { mutableStateOf(cfg.maxPositions.toString()) }
    var topN by rememberSaveable(cfg) { mutableStateOf(cfg.topN.toString()) }
    var minVolM by rememberSaveable(cfg) { mutableStateOf(cfg.minVolume.movePointLeft(6).plain()) }
    var cooldown by rememberSaveable(cfg) { mutableStateOf(cfg.cooldownHours.toString()) }

    Text("Pravidla bota", style = MaterialTheme.typography.titleMedium)
    if (!enabled) Text("Pro úpravu pravidel bota nejdřív zastav.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)

    Text("Nakupovat za:")
    Row(verticalAlignment = Alignment.CenterVertically) {
        listOf("USDT", "USDC", "EUR").forEach { q ->
            RadioButton(selected = quote == q, onClick = { quote = q }, enabled = enabled)
            Text(q, Modifier.padding(end = 12.dp))
        }
    }

    @Composable
    fun field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier) {
        OutlinedTextField(
            value = value, onValueChange = onChange, label = { Text(label) },
            singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = modifier,
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        field("Částka na nákup", amount, { amount = it }, Modifier.weight(1f))
        field("Max. pozic", maxPos, { maxPos = it }, Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        field("Zisk +%", tp, { tp = it }, Modifier.weight(1f))
        field("Ztráta −%", sl, { sl = it }, Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        field("Top N gainers", topN, { topN = it }, Modifier.weight(1f))
        field("Min. objem (mil.)", minVolM, { minVolM = it }, Modifier.weight(1f))
    }
    field("Pauza po prodeji (hodiny)", cooldown, { cooldown = it }, Modifier.fillMaxWidth())

    OutlinedButton(
        enabled = enabled,
        onClick = {
            val a = amount.toDec()
            val t = tp.toDec()
            val s = sl.toDec()
            val m = maxPos.trim().toIntOrNull()
            val n = topN.trim().toIntOrNull()
            val v = minVolM.toDec()
            val c = cooldown.trim().toIntOrNull()
            if (a == null || t == null || s == null || m == null || n == null || v == null || c == null ||
                a.signum() <= 0 || t.signum() <= 0 || s.signum() <= 0 || m !in 1..20 || n !in 1..100 || v.signum() < 0 || c < 0
            ) {
                onError("Zkontroluj pravidla – všechna pole musí být kladná čísla.")
            } else {
                onSave(BotConfig(quote, a, t, s, m, n, v.movePointRight(6), c))
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Uložit pravidla") }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

@SuppressLint("BatteryLife")
private fun requestIgnoreBattery(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        )
    } catch (e: Exception) {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}
