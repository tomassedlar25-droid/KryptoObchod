package cz.kryptoobchod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun SettingsScreen(vm: MainViewModel) {
    var key by rememberSaveable { mutableStateOf("") }
    var secret by rememberSaveable { mutableStateOf("") }
    var pass by rememberSaveable { mutableStateOf("") }
    var maxOrder by rememberSaveable { mutableStateOf(vm.maxOrderValue.plain()) }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Nastavení", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        // --- Region ---
        Text("Účet KuCoin", style = MaterialTheme.typography.titleMedium)
        Text(
            "Pokud ses registroval v EU (kucoin.com/eu), zvol EU. Jinak Global.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )
        listOf("EU" to "KuCoin EU (api.kucoin.eu)", "GLOBAL" to "KuCoin Global (api.kucoin.com)").forEach { (r, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = vm.region == r, onClick = { vm.changeRegion(r) })
                Text(label)
            }
        }

        HorizontalDivider(color = Color(0x22FFFFFF))

        // --- API klíče ---
        Text("API klíče", style = MaterialTheme.typography.titleMedium)
        Text(
            if (vm.hasKeys) "✔ Klíče jsou uložené (zašifrované v telefonu). Pro změnu je zadej znovu."
            else "Klíče zatím nejsou zadané.",
            color = if (vm.hasKeys) BuyGreen else Color.Gray,
        )
        OutlinedTextField(
            value = key, onValueChange = { key = it },
            label = { Text("API Key") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = secret, onValueChange = { secret = it },
            label = { Text("API Secret") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = pass, onValueChange = { pass = it },
            label = { Text("API Passphrase") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    vm.saveKeys(key, secret, pass)
                    key = ""; secret = ""; pass = ""
                },
                enabled = !vm.busy,
            ) { Text("Uložit a otestovat") }
            if (vm.hasKeys) {
                OutlinedButton(onClick = { vm.testConnection() }, enabled = !vm.busy) { Text("Test") }
            }
        }
        if (vm.hasKeys) {
            TextButton(onClick = { vm.deleteKeys() }) { Text("Smazat klíče z telefonu", color = SellRed) }
        }

        HorizontalDivider(color = Color(0x22FFFFFF))

        // --- Pojistka ---
        Text("Pojistka", style = MaterialTheme.typography.titleMedium)
        Text(
            "Aplikace nepustí příkaz s vyšší hodnotou než tento limit. Chrání tě před překlepem (např. o nulu navíc).",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = maxOrder, onValueChange = { maxOrder = it },
                label = { Text("Max. hodnota příkazu (USD)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { vm.setMaxOrder(maxOrder) }) { Text("Uložit") }
        }

        HorizontalDivider(color = Color(0x22FFFFFF))

        // --- Rady ---
        Text("Jak bezpečně vytvořit API klíč", style = MaterialTheme.typography.titleMedium)
        Text(
            """
            1. Na webu KuCoin otevři Profil → API Management → Create API.
            2. Jako typ zvol API Trading, jméno libovolné a vymysli si Passphrase (zapiš si ji).
            3. Oprávnění: nech General a zapni Spot Trading.
            4. NIKDY nezapínej Withdrawal (výběry) – kdyby klíč někdo ukradl, nemůže ti peníze poslat pryč.
            5. Zkopíruj Key, Secret a Passphrase sem. Secret se na KuCoinu ukáže jen jednou.
            """.trimIndent(),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "Krypto je velmi kolísavé. Obchoduj jen s penězi, jejichž ztrátu uneseš.",
            style = MaterialTheme.typography.bodySmall, color = Color.Gray,
        )
    }
}
