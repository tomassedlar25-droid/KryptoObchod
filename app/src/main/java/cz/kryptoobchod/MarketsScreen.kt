package cz.kryptoobchod

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun MarketsScreen(vm: MainViewModel, onOpenSettings: () -> Unit) {
    var showAdd by remember { mutableStateOf(false) }

    // Obnovuje ceny každých 10 sekund, dokud je obrazovka otevřená
    LaunchedEffect(vm.region) {
        while (true) {
            vm.refreshMarkets()
            delay(10_000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Trhy", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("KuCoin ${vm.region}", style = MaterialTheme.typography.labelMedium, color = Color.Gray)
            IconButton(onClick = { showAdd = true }) { Icon(Icons.Filled.Add, contentDescription = "Přidat pár") }
        }

        if (!vm.hasKeys) {
            Card(
                Modifier.fillMaxWidth().padding(16.dp).clickable { onOpenSettings() },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Text(
                    "Ceny vidíš i bez přihlášení. Pro obchodování nejdřív zadej API klíče v Nastavení →",
                    Modifier.padding(16.dp),
                )
            }
        }

        if (vm.tickers.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        LazyColumn(Modifier.fillMaxSize()) {
            items(vm.watchlist, key = { it }) { symbol ->
                MarketRow(
                    symbol = symbol,
                    ticker = vm.tickers[symbol],
                    onClick = { vm.select(symbol) },
                    onRemove = { vm.removeFromWatchlist(symbol) },
                )
                HorizontalDivider(color = Color(0x22FFFFFF))
            }
        }
    }

    if (showAdd) AddPairDialog(vm, onDismiss = { showAdd = false })
}

@Composable
private fun MarketRow(symbol: String, ticker: Ticker?, onClick: () -> Unit, onRemove: () -> Unit) {
    val change = ticker?.changeRate
    val color = if (change == null) Color.Gray else if (change.signum() >= 0) BuyGreen else SellRed
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(start = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(symbol.replace("-", " / "), fontWeight = FontWeight.SemiBold)
            Text("Objem 24 h: ${fmt(ticker?.volValue)}", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(fmt(ticker?.last), fontWeight = FontWeight.SemiBold)
            Text(fmtPct(change), color = color, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Filled.Close, contentDescription = "Odebrat", tint = Color.Gray)
        }
    }
}

@Composable
private fun AddPairDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val q = query.trim().uppercase()
    val results = vm.symbols.keys
        .filter { q.isEmpty() || it.contains(q) }
        .filter { it !in vm.watchlist }
        .sorted()
        .take(60)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Přidat obchodní pár") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Hledat (např. BTC, PEPE)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (vm.symbols.isEmpty()) Text("Seznam párů se načítá…")
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(results, key = { it }) { s ->
                        Text(
                            s.replace("-", " / "),
                            Modifier.fillMaxWidth().clickable {
                                vm.addToWatchlist(s)
                                onDismiss()
                            }.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Zavřít") } },
    )
}
