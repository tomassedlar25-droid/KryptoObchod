package cz.kryptoobchod

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

/** Pravidla bota. */
data class BotConfig(
    val quote: String = "USDT",                       // za co bot nakupuje (USDT / USDC / EUR)
    val amount: BigDecimal = BigDecimal("10"),        // částka na jeden nákup
    val takeProfitPct: BigDecimal = BigDecimal("10"), // prodat při zisku +X %
    val stopLossPct: BigDecimal = BigDecimal("5"),    // prodat při ztrátě −X %
    val maxPositions: Int = 3,                        // max. počet coinů najednou
    val topN: Int = 10,                               // kolik nejlepších gainers brát v úvahu
    val minVolume: BigDecimal = BigDecimal("1000000"),// min. objem za 24 h (v kotační měně)
    val cooldownHours: Int = 6,                       // po prodeji tentýž coin X hodin nekupovat
) {
    fun toJson(): JSONObject = JSONObject()
        .put("quote", quote).put("amount", amount.plain())
        .put("tp", takeProfitPct.plain()).put("sl", stopLossPct.plain())
        .put("maxPos", maxPositions).put("topN", topN)
        .put("minVol", minVolume.plain()).put("cooldown", cooldownHours)

    companion object {
        fun fromJson(o: JSONObject): BotConfig {
            val d = BotConfig()
            return BotConfig(
                quote = o.optString("quote", d.quote),
                amount = o.dec("amount") ?: d.amount,
                takeProfitPct = o.dec("tp") ?: d.takeProfitPct,
                stopLossPct = o.dec("sl") ?: d.stopLossPct,
                maxPositions = o.optInt("maxPos", d.maxPositions),
                topN = o.optInt("topN", d.topN),
                minVolume = o.dec("minVol") ?: d.minVolume,
                cooldownHours = o.optInt("cooldown", d.cooldownHours),
            )
        }
    }
}

/** Coin, který bot koupil a hlídá. */
data class BotPosition(
    val symbol: String,
    val base: String,
    val quote: String,
    val size: BigDecimal,
    val entryPrice: BigDecimal,
    val cost: BigDecimal,
    val openedAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol).put("base", base).put("quote", quote)
        .put("size", size.plain()).put("entry", entryPrice.plain())
        .put("cost", cost.plain()).put("openedAt", openedAt)

    companion object {
        fun fromJson(o: JSONObject) = BotPosition(
            symbol = o.getString("symbol"),
            base = o.getString("base"),
            quote = o.optString("quote", "USDT"),
            size = o.dec("size") ?: BigDecimal.ZERO,
            entryPrice = o.dec("entry") ?: BigDecimal.ZERO,
            cost = o.dec("cost") ?: BigDecimal.ZERO,
            openedAt = o.optLong("openedAt"),
        )
    }
}

data class LogEntry(val time: Long, val text: String)

object Bot {
    private val STABLES = setOf(
        "USDT", "USDC", "DAI", "TUSD", "FDUSD", "USDD", "PYUSD", "USDP", "BUSD", "USDE", "USD1",
        "EUR", "EURC", "EURT", "EURI", "PAXG", "XAUT",
    )
    private val LEVERAGED = Regex("^.+\\d[LS]$") // pákové tokeny typu BTC3L, ETH3S

    private var store: SecureStore? = null
    private val mutex = Mutex()
    private var symbolsCache: Map<String, SymbolInfo> = emptyMap()
    private var symbolsRegion = ""
    private val cooldowns = HashMap<String, Long>()

    var running by mutableStateOf(false)
    var config by mutableStateOf(BotConfig())
        private set
    var positions by mutableStateOf<List<BotPosition>>(emptyList())
        private set
    var gainers by mutableStateOf<List<Ticker>>(emptyList())
        private set
    var log by mutableStateOf<List<LogEntry>>(emptyList())
        private set
    var lastCheck by mutableStateOf(0L)
        private set
    var realizedPnl by mutableStateOf(BigDecimal.ZERO)
        private set

    // ---------- Načtení a ukládání ----------

    fun init(context: Context) {
        if (store != null) return
        val s = SecureStore(context.applicationContext)
        store = s
        try {
            s.getPlain("botConfig")?.let { config = BotConfig.fromJson(JSONObject(it)) }
            s.getPlain("botPositions")?.let {
                val arr = JSONArray(it)
                positions = (0 until arr.length()).map { i -> BotPosition.fromJson(arr.getJSONObject(i)) }
            }
            s.getPlain("botLog")?.let {
                val arr = JSONArray(it)
                log = (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    LogEntry(o.getLong("t"), o.getString("m"))
                }
            }
            s.getPlain("botCooldowns")?.let {
                val o = JSONObject(it)
                o.keys().forEach { k -> cooldowns[k] = o.getLong(k) }
            }
            realizedPnl = s.getPlain("botPnl")?.toDec() ?: BigDecimal.ZERO
        } catch (e: Exception) {
            // poškozená data – začneme načisto
        }
    }

    private fun savePositions() {
        val arr = JSONArray()
        positions.forEach { arr.put(it.toJson()) }
        store?.putPlain("botPositions", arr.toString())
    }

    private fun saveCooldowns() {
        val o = JSONObject()
        val now = System.currentTimeMillis()
        cooldowns.filterValues { it > now }.forEach { (k, v) -> o.put(k, v) }
        store?.putPlain("botCooldowns", o.toString())
    }

    fun updateConfig(context: Context, cfg: BotConfig) {
        init(context)
        config = cfg
        store?.putPlain("botConfig", cfg.toJson().toString())
        addLog("Pravidla uložena")
    }

    fun addLog(text: String, dedupe: Boolean = false) {
        if (dedupe && log.firstOrNull()?.text == text) return
        log = (listOf(LogEntry(System.currentTimeMillis(), text)) + log).take(100)
        val arr = JSONArray()
        log.forEach { arr.put(JSONObject().put("t", it.time).put("m", it.text)) }
        store?.putPlain("botLog", arr.toString())
    }

    // ---------- Výběr gainers ----------

    fun computeGainers(
        tickers: Map<String, Ticker>,
        symbols: Map<String, SymbolInfo>,
        cfg: BotConfig,
    ): List<Ticker> = tickers.values
        .filter { t ->
            val info = symbols[t.symbol] ?: return@filter false
            info.quote == cfg.quote &&
                info.base !in STABLES &&
                !LEVERAGED.matches(info.base) &&
                t.last != null &&
                (t.changeRate?.signum() ?: 0) > 0 &&
                (t.volValue ?: BigDecimal.ZERO) >= cfg.minVolume
        }
        .sortedByDescending { it.changeRate }
        .take(cfg.topN)

    fun pctChange(entry: BigDecimal, now: BigDecimal): BigDecimal =
        if (entry.signum() <= 0) BigDecimal.ZERO
        else now.subtract(entry).divide(entry, 6, RoundingMode.HALF_UP).multiply(BigDecimal(100))

    // ---------- Hlavní smyčka (volá BotService každých 30 s) ----------

    suspend fun tick(context: Context) = mutex.withLock {
        init(context)
        val s = store ?: return@withLock
        val api = createApi(s)
        try {
            val region = s.getPlain("region") ?: "EU"
            if (symbolsCache.isEmpty() || symbolsRegion != region) {
                symbolsCache = api.symbols().associateBy { it.symbol }
                symbolsRegion = region
            }
            val tickers = api.allTickers()
            val cfg = config
            gainers = computeGainers(tickers, symbolsCache, cfg)
            lastCheck = System.currentTimeMillis()

            // 1) Prodeje: take profit / stop loss
            for (p in positions) {
                val last = tickers[p.symbol]?.last ?: continue
                val pct = pctChange(p.entryPrice, last)
                if (pct >= cfg.takeProfitPct) {
                    sellInternal(api, p, "zisk ${pct.setScale(1, RoundingMode.HALF_UP).toPlainString()} %")
                } else if (pct <= cfg.stopLossPct.negate()) {
                    sellInternal(api, p, "stop loss ${pct.setScale(1, RoundingMode.HALF_UP).toPlainString()} %")
                }
            }

            // 2) Nákupy: nejlepší gainers, které ještě nedržíme
            if (positions.size < cfg.maxPositions) {
                val now = System.currentTimeMillis()
                val candidates = gainers.filter { g ->
                    positions.none { it.symbol == g.symbol } && (cooldowns[g.symbol] ?: 0L) < now
                }
                if (candidates.isNotEmpty()) {
                    val maxOrder = s.getPlain("maxOrder")?.toDec() ?: BigDecimal("100")
                    if (cfg.amount > maxOrder) {
                        addLog("Částka ${cfg.amount.plain()} je vyšší než pojistka ${maxOrder.plain()} USD – nenakupuji.", dedupe = true)
                        return@withLock
                    }
                    var free = api.accounts().filter { it.currency == cfg.quote }
                        .fold(BigDecimal.ZERO) { a, b -> a + b.available }
                    for (g in candidates) {
                        if (positions.size >= cfg.maxPositions) break
                        if (free < cfg.amount) {
                            addLog("Nedostatek ${cfg.quote} na nákup (volných ${fmt(free)}).", dedupe = true)
                            break
                        }
                        if (buyInternal(api, g)) free -= cfg.amount
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("Chyba: ${e.message}", dedupe = true)
        }
    }

    private suspend fun buyInternal(api: KucoinApi, g: Ticker): Boolean {
        val cfg = config
        val info = symbolsCache[g.symbol] ?: return false
        val funds = cfg.amount.roundDown(info.quoteIncrement)
        val minFunds = info.minFunds
        if (minFunds != null && funds < minFunds) return false

        val orderId = api.placeOrder(
            PreparedOrder(g.symbol, "buy", "market", size = null, funds = funds.plain(), price = null, summary = "", warning = null)
        )
        // Zjistíme, kolik se skutečně koupilo
        val detail = try {
            delay(1500)
            api.orderDetail(orderId, g.symbol)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val last = g.last ?: BigDecimal.ONE
        val size = detail?.dealSize?.takeIf { it.signum() > 0 }
            ?: funds.divide(last, 12, RoundingMode.DOWN).roundDown(info.baseIncrement)
        val cost = detail?.dealFunds?.takeIf { it.signum() > 0 } ?: funds
        if (size.signum() <= 0) {
            addLog("Nákup ${info.base} se neprovedl.")
            return false
        }
        val entry = cost.divide(size, 12, RoundingMode.HALF_UP)
        positions = positions + BotPosition(g.symbol, info.base, info.quote, size, entry, cost, System.currentTimeMillis())
        savePositions()
        addLog("KOUPENO ${info.base} za ${fmt(cost)} ${info.quote} @ ${fmt(entry)} (24 h ${fmtPct(g.changeRate)})")
        return true
    }

    private suspend fun sellInternal(api: KucoinApi, p: BotPosition, reason: String) {
        val info = symbolsCache[p.symbol]
        if (info == null) {
            addLog("Pár ${p.symbol} už nejde obchodovat – pozice odebrána, zkontroluj účet.")
            removePosition(p)
            return
        }
        val avail = api.accounts().filter { it.currency == p.base }
            .fold(BigDecimal.ZERO) { a, b -> a + b.available }
        val size = p.size.min(avail).roundDown(info.baseIncrement)
        if (size.signum() == 0 || size < info.baseMinSize) {
            addLog("${p.base}: na účtu není dost k prodeji (${fmt(avail)}) – pozice odebrána.")
            removePosition(p)
            return
        }
        val orderId = api.placeOrder(
            PreparedOrder(p.symbol, "sell", "market", size = size.plain(), funds = null, price = null, summary = "", warning = null)
        )
        val detail = try {
            delay(1500)
            api.orderDetail(orderId, p.symbol)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        removePosition(p)
        cooldowns[p.symbol] = System.currentTimeMillis() + config.cooldownHours * 3_600_000L
        saveCooldowns()

        val proceeds = detail?.dealFunds
        if (proceeds == null || proceeds.signum() <= 0) {
            addLog("PRODÁNO ${p.base} ($reason) – výsledek se nepodařilo zjistit.")
            return
        }
        val pnl = proceeds - p.cost
        realizedPnl += pnl
        store?.putPlain("botPnl", realizedPnl.plain())
        val pnlPct = pctChange(p.cost, proceeds).setScale(1, RoundingMode.HALF_UP).toPlainString()
        val sign = if (pnl.signum() >= 0) "+" else ""
        addLog("PRODÁNO ${p.base} ($reason) za ${fmt(proceeds)} ${p.quote} → $sign${fmt(pnl)} ${p.quote} ($sign$pnlPct %)")
    }

    private fun removePosition(p: BotPosition) {
        positions = positions.filter { it.symbol != p.symbol }
        savePositions()
    }

    /** Ruční prodej pozice z obrazovky bota. */
    suspend fun manualSell(context: Context, p: BotPosition) = mutex.withLock {
        init(context)
        val s = store ?: return@withLock
        val api = createApi(s)
        if (symbolsCache.isEmpty()) {
            symbolsCache = api.symbols().associateBy { it.symbol }
            symbolsRegion = s.getPlain("region") ?: "EU"
        }
        try {
            sellInternal(api, p, "ručně")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("Ruční prodej ${p.base} selhal: ${e.message}")
            throw e
        }
    }

    /** Zapomene pozici bez prodeje (např. když jsi coin prodal sám v aplikaci KuCoin). */
    fun forgetPosition(p: BotPosition) {
        removePosition(p)
        addLog("Pozice ${p.base} odebrána z hlídání (bez prodeje).")
    }
}
