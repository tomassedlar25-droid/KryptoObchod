package cz.kryptoobchod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun TradeScreen(vm: MainViewModel, symbol: String, snackbar: SnackbarHostState) {
    val info = vm.symbols[symbol]
    val ticker = vm.tickers[symbol]
    val base = info?.base ?: symbol.substringBefore("-")
    val quote = info?.quote ?: symbol.substringAfter("-")

    var side by rememberSaveable { mutableStateOf("buy") }
    var type by rememberSaveable { mutableStateOf("market") }
    var amount by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<PreparedOrder?>(null) }

    LaunchedEffect(symbol) {
        vm.loadDetail()
        while (true) {
            delay(10_000)
            vm.refreshMarkets()
        }
    }
    LaunchedEffect(type) {
        if (type == "limit" && price.isBlank()) ticker?.last?.let { price = it.plain() }
    }

    val isBuy = side == "buy"
    val sideColor = if (isBuy) BuyGreen else SellRed
    val availQuote = vm.available(quote)
    val availBase = vm.available(base)

    fun pctAmount(pct: Int): String {
        val f = BigDecimal(pct).divide(BigDecimal(100))
        val result: BigDecimal? = when {
            isBuy && type == "market" -> availQuote.multiply(f).roundDown(info?.quoteIncrement ?: BigDecimal.ZERO)
            !isBuy -> availBase.multiply(f).roundDown(info?.baseIncrement ?: BigDecimal.ZERO)
            else -> {
                val p = price.toDec()
                if (p == null || p.signum() <= 0) null
                else availQuote.multiply(f).divide(p, 12, RoundingMode.DOWN)
                    .roundDown(info?.baseIncrement ?: BigDecimal.ZERO)
            }
        }
        return result?.plain() ?: ""
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // --- Hlavička ---
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.closeDetail() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zpět")
                }
                Text("$base / $quote", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { vm.loadDetail() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Obnovit")
                }
            }
            val change = ticker?.changeRate
            Text("${fmt(ticker?.last)} $quote", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(
                "${fmtPct(change)} za 24 h   ·   max ${fmt(ticker?.high)}   ·   min ${fmt(ticker?.low)}",
                color = if (change == null) Color.Gray else if (change.signum() >= 0) BuyGreen else SellRed,
                style = MaterialTheme.typography.bodySmall,
            )

            // --- Graf ---
            Row {
                listOf("15min" to "15 min", "1hour" to "1 h", "4hour" to "4 h", "1day" to "1 den").forEach { (t, label) ->
                    TextButton(onClick = { vm.changeCandleType(t) }) {
                        Text(
                            label,
                            fontWeight = if (vm.candleType == t) FontWeight.Bold else FontWeight.Normal,
                            color = if (vm.candleType == t) MaterialTheme.colorScheme.primary else Color.Gray,
                        )
                    }
                }
            }
            PriceChart(vm.candles, Modifier.fillMaxWidth().height(200.dp))

            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Color(0x22FFFFFF))

            // --- Obchodní formulář ---
            if (!vm.hasKeys) {
                Text("Pro obchodování zadej API klíče v Nastavení.", color = Color.Gray)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToggleButton("Koupit", isBuy, BuyGreen, Modifier.weight(1f)) { side = "buy"; amount = "" }
                    ToggleButton("Prodat", !isBuy, SellRed, Modifier.weight(1f)) { side = "sell"; amount = "" }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToggleButton("Tržní", type == "market", MaterialTheme.colorScheme.primary, Modifier.weight(1f)) {
                        type = "market"; amount = ""
                    }
                    ToggleButton("Limitní", type == "limit", MaterialTheme.colorScheme.primary, Modifier.weight(1f)) {
                        type = "limit"; amount = ""
                    }
                }
                Text(
                    if (type == "market") "Tržní příkaz se provede hned za aktuální cenu."
                    else "Limitní příkaz čeká, dokud cena nedosáhne tvé hodnoty.",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                )
                Text(
                    "K dispozici: " + if (isBuy) "${fmt(availQuote)} $quote" else "${fmt(availBase)} $base",
                    style = MaterialTheme.typography.bodyMedium,
                )

                if (type == "limit") {
                    OutlinedTextField(
                        value = price, onValueChange = { price = it },
                        label = { Text("Limitní cena ($quote)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    value = amount, onValueChange = { amount = it },
                    label = { Text(if (type == "market" && isBuy) "Za kolik ($quote)" else "Množství ($base)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(25, 50, 100).forEach { pct ->
                        OutlinedButton(onClick = { amount = pctAmount(pct) }, modifier = Modifier.weight(1f)) {
                            Text("$pct %")
                        }
                    }
                }

                // Odhad
                val a = amount.toDec()
                val last = ticker?.last
                val estimate = when {
                    a == null || a.signum() <= 0 -> null
                    type == "market" && isBuy && last != null && last.signum() > 0 ->
                        "≈ ${fmt(a.divide(last, 10, RoundingMode.DOWN))} $base"
                    type == "market" && !isBuy && last != null -> "≈ ${fmt(a.multiply(last))} $quote"
                    type == "limit" -> price.toDec()?.let { "Celkem ${fmt(a.multiply(it))} $quote" }
                    else -> null
                }
                if (estimate != null) Text(estimate, color = Color.Gray)
                Text(
                    "Limit na jeden příkaz: ${fmt(vm.maxOrderValue)} USD (změníš v Nastavení)",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                )

                Button(
                    onClick = {
                        try {
                            pending = vm.prepareOrder(symbol, side, type, amount, price)
                        } catch (e: IllegalArgumentException) {
                            vm.message = e.message
                        }
                    },
                    enabled = !vm.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = sideColor, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text(if (isBuy) "Koupit $base" else "Prodat $base", fontWeight = FontWeight.Bold)
                }

                // --- Otevřené příkazy ---
                if (vm.openOrders.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Otevřené příkazy", style = MaterialTheme.typography.titleMedium)
                    vm.openOrders.forEach { o ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${if (o.side == "buy") "Nákup" else "Prodej"} ${fmt(o.size)} $base @ ${fmt(o.price)}",
                                    color = if (o.side == "buy") BuyGreen else SellRed,
                                )
                                Text(
                                    "Vyplněno ${fmt(o.dealSize)} · ${fmtTime(o.createdAt)}",
                                    style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                                )
                            }
                            TextButton(onClick = { vm.cancelOrder(o) }, enabled = !vm.busy) { Text("Zrušit") }
                        }
                    }
                }

                // --- Historie ---
                if (vm.fills.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Moje poslední obchody", style = MaterialTheme.typography.titleMedium)
                    vm.fills.take(10).forEach { f ->
                        Row {
                            Text(
                                "${if (f.side == "buy") "Nákup" else "Prodej"} ${fmt(f.size)} @ ${fmt(f.price)}",
                                color = if (f.side == "buy") BuyGreen else SellRed,
                                modifier = Modifier.weight(1f),
                            )
                            Text(fmtTime(f.createdAt), color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    pending?.let { p ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Potvrdit příkaz") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p.summary, fontWeight = FontWeight.SemiBold)
                    p.warning?.let { Text(it, color = SellRed) }
                    Text(
                        "Obchoduješ se skutečnými penězi. Odeslaný tržní příkaz nejde vrátit.",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.submitOrder(p) { amount = "" }
                        pending = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (p.side == "buy") BuyGreen else SellRed,
                        contentColor = Color.White,
                    ),
                ) { Text("Odeslat") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Zrušit") } },
        )
    }
}

@Composable
private fun ToggleButton(text: String, selected: Boolean, color: Color, modifier: Modifier, onClick: () -> Unit) {
    if (selected) {
        Button(
            onClick = onClick,
            modifier = modifier,
            colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
        ) { Text(text) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(text, color = Color.LightGray) }
    }
}
