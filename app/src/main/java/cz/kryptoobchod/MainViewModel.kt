package cz.kryptoobchod

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SecureStore(app)

    var region by mutableStateOf(store.getPlain("region") ?: "EU")
        private set
    var maxOrderValue by mutableStateOf(store.getPlain("maxOrder")?.toDec() ?: BigDecimal("100"))
        private set
    var hasKeys by mutableStateOf(store.hasSecret("apiKey"))
        private set

    var symbols by mutableStateOf<Map<String, SymbolInfo>>(emptyMap())
        private set
    var watchlist by mutableStateOf(
        store.getPlain("watchlist")?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
    )
        private set
    var tickers by mutableStateOf<Map<String, Ticker>>(emptyMap())
        private set
    var balances by mutableStateOf<List<Balance>>(emptyList())
        private set

    var selected by mutableStateOf<String?>(null)
        private set
    var candleType by mutableStateOf("1hour")
        private set
    var candles by mutableStateOf<List<Candle>>(emptyList())
        private set
    var openOrders by mutableStateOf<List<OpenOrder>>(emptyList())
        private set
    var fills by mutableStateOf<List<Fill>>(emptyList())
        private set

    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    val baseUrl: String
        get() = if (region == "EU") "https://api.kucoin.eu" else "https://api.kucoin.com"

    private fun api(): KucoinApi = createApi(store)

    private fun launchSafe(showBusy: Boolean = false, quiet: Boolean = false, block: suspend () -> Unit): Job =
        viewModelScope.launch {
            if (showBusy) busy = true
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!quiet || message == null) message = e.message ?: e.toString()
            } finally {
                if (showBusy) busy = false
            }
        }

    // ---------- Trhy ----------

    fun refreshMarkets() = launchSafe(quiet = true) {
        val a = api()
        if (symbols.isEmpty()) {
            val list = a.symbols().associateBy { it.symbol }
            symbols = list
            val valid = watchlist.filter { it in list }
            if (valid.isEmpty()) saveWatchlist(defaultWatchlist(list)) else watchlist = valid
        }
        tickers = a.allTickers()
    }

    private fun defaultWatchlist(list: Map<String, SymbolInfo>): List<String> {
        val bases = listOf("BTC", "ETH", "SOL", "XRP", "ADA", "DOGE")
        val quotes = listOf("USDT", "USDC", "EUR")
        return bases.mapNotNull { b -> quotes.map { q -> "$b-$q" }.firstOrNull { it in list } }
    }

    private fun saveWatchlist(list: List<String>) {
        watchlist = list
        store.putPlain("watchlist", list.joinToString(","))
    }

    fun addToWatchlist(symbol: String) {
        if (symbol !in watchlist) saveWatchlist(watchlist + symbol)
    }

    fun removeFromWatchlist(symbol: String) = saveWatchlist(watchlist - symbol)

    // ---------- Detail páru ----------

    fun select(symbol: String) {
        selected = symbol
        candles = emptyList()
        openOrders = emptyList()
        fills = emptyList()
    }

    fun closeDetail() {
        selected = null
    }

    fun changeCandleType(type: String) {
        candleType = type
        val s = selected ?: return
        launchSafe { candles = api().candles(s, type) }
    }

    fun loadDetail() {
        val s = selected ?: return
        launchSafe { candles = api().candles(s, candleType) }
        if (hasKeys) launchSafe {
            val a = api()
            balances = a.accounts()
            val o = a.activeOrders(s)
            val f = a.fills(s)
            if (selected == s) {
                openOrders = o
                fills = f
            }
        }
    }

    fun available(currency: String): BigDecimal =
        balances.filter { it.currency == currency }.fold(BigDecimal.ZERO) { acc, b -> acc + b.available }

    /** Přibližná hodnota v USD (přes páry s USDT/USDC). */
    fun usdValue(currency: String, amount: BigDecimal): BigDecimal? {
        if (currency in setOf("USDT", "USDC", "USD")) return amount
        for (q in listOf("USDT", "USDC")) {
            tickers["$currency-$q"]?.last?.let { return it.multiply(amount) }
        }
        for (q in listOf("USDT", "USDC")) {
            tickers["$q-$currency"]?.last?.takeIf { it.signum() > 0 }?.let {
                return amount.divide(it, 8, RoundingMode.HALF_UP)
            }
        }
        return null
    }

    // ---------- Obchodování ----------

    /** Zkontroluje a zaokrouhlí příkaz. Při chybě vyhodí IllegalArgumentException s českou zprávou. */
    fun prepareOrder(symbol: String, side: String, type: String, amountText: String, priceText: String): PreparedOrder {
        val info = symbols[symbol] ?: throw IllegalArgumentException("Informace o páru se ještě načítají, zkus to za chvíli.")
        val last = tickers[symbol]?.last
        val amount = amountText.toDec()
        if (amount == null || amount.signum() <= 0) throw IllegalArgumentException("Zadej platné množství.")
        val isBuy = side == "buy"
        val sideText = if (isBuy) "NÁKUP" else "PRODEJ"

        fun checkMinFunds(value: BigDecimal) {
            val min = info.minFunds ?: return
            if (value < min) throw IllegalArgumentException("Minimální hodnota příkazu je ${fmt(min)} ${info.quote}.")
        }

        fun checkMaxValue(value: BigDecimal) {
            val usd = usdValue(info.quote, value)
                ?: if (info.quote == "EUR") value
                else throw IllegalArgumentException("Nelze ověřit hodnotu příkazu, zkus to za chvíli.")
            if (usd > maxOrderValue) throw IllegalArgumentException(
                "Příkaz (cca ${fmt(usd)} USD) překračuje tvůj limit ${fmt(maxOrderValue)} USD. Limit změníš v Nastavení."
            )
        }

        if (type == "market" && isBuy) {
            val funds = amount.roundDown(info.quoteIncrement)
            checkMinFunds(funds)
            checkMaxValue(funds)
            val approx = last?.takeIf { it.signum() > 0 }
                ?.let { " (cca ${fmt(funds.divide(it, 10, RoundingMode.DOWN))} ${info.base})" } ?: ""
            return PreparedOrder(
                symbol, side, type, size = null, funds = funds.plain(), price = null,
                summary = "Tržní $sideText ${info.base} za ${funds.plain()} ${info.quote}$approx",
                warning = null,
            )
        }

        val size = amount.roundDown(info.baseIncrement)
        if (size < info.baseMinSize || size.signum() == 0) {
            throw IllegalArgumentException("Minimální množství je ${info.baseMinSize.plain()} ${info.base}.")
        }

        if (type == "market") {
            val est = last?.multiply(size) ?: throw IllegalArgumentException("Cena se ještě načítá, zkus to za chvíli.")
            checkMinFunds(est)
            checkMaxValue(est)
            return PreparedOrder(
                symbol, side, type, size = size.plain(), funds = null, price = null,
                summary = "Tržní $sideText ${size.plain()} ${info.base} (cca ${fmt(est)} ${info.quote})",
                warning = null,
            )
        }

        val price = priceText.toDec()?.roundDown(info.priceIncrement)
        if (price == null || price.signum() <= 0) throw IllegalArgumentException("Zadej platnou limitní cenu.")
        val value = price.multiply(size)
        checkMinFunds(value)
        checkMaxValue(value)
        var warning: String? = null
        if (last != null && last.signum() > 0) {
            val diff = price.subtract(last).divide(last, 4, RoundingMode.HALF_UP).multiply(BigDecimal(100))
            if (isBuy && diff > BigDecimal(2)) warning = "Pozor: kupuješ o ${diff.plain()} % dráž, než je aktuální cena – příkaz se provede hned za horší cenu."
            if (!isBuy && diff < BigDecimal(-2)) warning = "Pozor: prodáváš o ${diff.negate().plain()} % levněji, než je aktuální cena – příkaz se provede hned za horší cenu."
        }
        return PreparedOrder(
            symbol, side, type, size = size.plain(), funds = null, price = price.plain(),
            summary = "Limitní $sideText ${size.plain()} ${info.base} za ${price.plain()} ${info.quote} (celkem ${fmt(value)} ${info.quote})",
            warning = warning,
        )
    }

    fun submitOrder(order: PreparedOrder, onSuccess: () -> Unit) = launchSafe(showBusy = true) {
        api().placeOrder(order)
        message = "Příkaz odeslán ✔"
        onSuccess()
        delay(1000)
        loadDetail()
    }

    fun cancelOrder(order: OpenOrder) = launchSafe(showBusy = true) {
        api().cancelOrder(order.id, order.symbol)
        message = "Příkaz zrušen"
        delay(500)
        loadDetail()
    }

    // ---------- Portfolio ----------

    fun refreshBalances() {
        if (!hasKeys) return
        launchSafe { balances = api().accounts() }
    }

    // ---------- Bot ----------

    fun botSellNow(p: BotPosition) = launchSafe(showBusy = true) {
        Bot.manualSell(getApplication(), p)
        message = "Prodáno ✔"
        refreshBalances()
    }

    fun botForget(p: BotPosition) = launchSafe(showBusy = true) {
        Bot.forgetPosition(getApplication(), p)
    }

    // ---------- Nastavení ----------

    fun saveKeys(key: String, secret: String, pass: String) {
        if (key.isBlank() || secret.isBlank() || pass.isBlank()) {
            message = "Vyplň všechna tři pole."
            return
        }
        store.putSecret("apiKey", key.trim())
        store.putSecret("apiSecret", secret.trim())
        store.putSecret("apiPass", pass.trim())
        hasKeys = true
        testConnection()
    }

    fun testConnection() = launchSafe(showBusy = true) {
        val b = api().accounts()
        balances = b
        message = "Připojení funguje ✔ (měn na obchodním účtu: ${b.size})"
    }

    fun deleteKeys() {
        listOf("apiKey", "apiSecret", "apiPass").forEach { store.removeSecret(it) }
        hasKeys = false
        balances = emptyList()
        message = "API klíče smazány z telefonu"
    }

    fun changeRegion(newRegion: String) {
        if (newRegion == region) return
        region = newRegion
        store.putPlain("region", newRegion)
        symbols = emptyMap()
        tickers = emptyMap()
        balances = emptyList()
        refreshMarkets()
    }

    fun setMaxOrder(text: String) {
        val v = text.toDec()
        if (v == null || v.signum() <= 0) {
            message = "Zadej kladné číslo."
            return
        }
        maxOrderValue = v
        store.putPlain("maxOrder", v.plain())
        message = "Limit uložen: ${v.plain()} USD"
    }
}
