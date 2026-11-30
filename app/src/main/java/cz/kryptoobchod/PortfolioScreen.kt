package cz.kryptoobchod

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.math.BigDecimal

@Composable
fun PortfolioScreen(vm: MainViewModel, onOpenSettings: () -> Unit) {
    LaunchedEffect(Unit) {
        vm.refreshBalances()
        if (vm.tickers.isEmpty()) vm.refreshMarkets()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Portfolio", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.refreshBalances(); vm.refreshMarkets() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Obnovit")
            }
        }

        if (!vm.hasKeys) {
            Text(
                "Zadej API klíče v Nastavení, abys viděl své zůstatky →",
                Modifier.padding(16.dp).clickable { onOpenSettings() },
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            BalancesList(vm)
        }
    }
}

@Composable
private fun BalancesList(vm: MainViewModel) {
    Column(Modifier.fillMaxSize()) {
        val values = vm.balances.map { it to vm.usdValue(it.currency, it.balance) }
        val total = values.mapNotNull { it.second }.fold(BigDecimal.ZERO) { acc, v -> acc + v }

        Column(Modifier.padding(16.dp)) {
            Text("Celková hodnota (odhad)", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
            Text("≈ ${fmt(total)} USD", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Obchodní účet KuCoin", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
        }

        if (vm.balances.isEmpty()) {
            Text(
                "Na obchodním (Trading) účtu nemáš žádné prostředky. V aplikaci KuCoin je převeď z účtu Funding na Trading.",
                Modifier.padding(16.dp), color = Color.Gray,
            )
        }

        LazyColumn {
            items(values, key = { it.first.currency }) { (b, usd) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(b.currency, fontWeight = FontWeight.SemiBold)
                        if (b.holds.signum() > 0) {
                            Text(
                                "V otevřených příkazech: ${fmt(b.holds)}",
                                style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(fmt(b.balance), fontWeight = FontWeight.SemiBold)
                        Text(
                            if (usd != null) "≈ ${fmt(usd)} USD" else "",
                            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
                        )
                    }
                }
                HorizontalDivider(color = Color(0x22FFFFFF))
            }
        }
    }
}
