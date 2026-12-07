package cz.kryptoobchod

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode

/** Záložka Obchody: uzavřené obchody bota a jejich souhrn. */
@Composable
fun TradesScreen() {
    val context = LocalContext.current
    Bot.init(context)
    val trades = Bot.trades
    val known = trades.filter { it.pnl != null }
    val wins = known.count { (it.pnl ?: BigDecimal.ZERO).signum() > 0 }
    val total = known.fold(BigDecimal.ZERO) { a, t -> a + (t.pnl ?: BigDecimal.ZERO) }
    val quote = trades.firstOrNull()?.quote ?: Bot.config.quote

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                "Uzavřené obchody",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Počet obchodů: ${trades.size}")
                    if (known.isNotEmpty()) {
                        val rate = BigDecimal(wins * 100).divide(BigDecimal(known.size), 0, RoundingMode.HALF_UP)
                        Text("Ziskových: $wins z ${known.size} ($rate %)")
                        Text(
                            "Celkem: ${sign(total)}${fmt(total)} $quote",
                            color = if (total.signum() >= 0) BuyGreen else SellRed,
                            fontWeight = FontWeight.Bold,
                        )
                        val avg = total.divide(BigDecimal(known.size), 6, RoundingMode.HALF_UP)
                        Text("Průměr na obchod: ${sign(avg)}${fmt(avg)} $quote", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                    if (known.size in 1..29) {
                        Text(
                            "Na spolehlivé hodnocení strategie je potřeba aspoň 30 obchodů.",
                            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                        )
                    }
                    OutlinedButton(
                        onClick = { shareText(context, "Obchody bota (CSV)", Bot.tradesCsv()) },
                        enabled = trades.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Sdílet obchody (CSV)") }
                    var confirm by remember { mutableStateOf(false) }
                    TextButton(
                        onClick = { if (confirm) { Bot.clearTrades(); confirm = false } else confirm = true },
                        enabled = trades.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (confirm) "Opravdu smazat? Klepni znovu" else "Smazat historii",
                            color = if (confirm) SellRed else Color.Gray,
                        )
                    }
                }
            }
        }
        if (trades.isEmpty()) {
            item { Text("Bot zatím žádný obchod neuzavřel.", color = Color.Gray) }
        }
        items(trades) { t -> TradeRow(t) }
        item { Text("", Modifier.padding(bottom = 16.dp)) }
    }
}

@Composable
private fun TradeRow(t: ClosedTrade) {
    val pnl = t.pnl
    val color = when {
        pnl == null -> Color.Gray
        pnl.signum() >= 0 -> BuyGreen
        else -> SellRed
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t.base, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(
                    if (pnl == null) "výsledek neznámý"
                    else "${sign(pnl)}${fmt(pnl)} ${t.quote}" +
                        (t.pnlPct?.let { "  (${sign(it)}${it.setScale(1, RoundingMode.HALF_UP).toPlainString()} %)" } ?: ""),
                    color = color, fontWeight = FontWeight.Bold,
                )
            }
            if (t.entryPrice != null || t.exitPrice != null) {
                Text(
                    "Nákup ${fmt(t.entryPrice)} → prodej ${fmt(t.exitPrice)} · vloženo ${fmt(t.cost)} ${t.quote}",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                )
            }
            Text(
                "${t.reason} · ${fmtTime(t.closedAt)}" +
                    (if (t.openedAt > 0) " · drženo ${held(t.closedAt - t.openedAt)}" else ""),
                style = MaterialTheme.typography.bodySmall, color = Color.Gray,
            )
        }
    }
}

private fun sign(d: BigDecimal) = if (d.signum() > 0) "+" else ""

private fun held(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 60 -> "$min min"
        min < 48 * 60 -> "${min / 60} h ${min % 60} min"
        else -> "${min / (24 * 60)} dní"
    }
}

/** Otevře systémové sdílení (e-mail, Disk, zprávy…) s daným textem. */
fun shareText(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
