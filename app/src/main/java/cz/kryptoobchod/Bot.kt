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
    val topN: Int = 20,                               // kolik nejlepších gainers brát v úvahu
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
    val stopOrderId: String? = null,   // stop loss ležící na burze
    val stopPrice: BigDecimal? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol).put("base", base).put("quote", quote)
        .put("size", size.plain()).put("entry", entryPrice.plain())
        .put("cost", cost.plain()).put("openedAt", openedAt)
        .put("stopId", stopOrderId ?: JSONObject.NULL)
        .put("stopPrice", stopPrice?.plain() ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = BotPosition(
            symbol = o.getString("symbol"),
            base = o.getString("base"),
            quote = o.optString("quote", "USDT"),
            size = o.dec("size") ?: BigDecimal.ZERO,
            entryPrice = o.dec("entry") ?: BigDecimal.ZERO,
            cost = o.dec("cost") ?: BigDecimal.ZERO,
            openedAt = o.optLong("openedAt"),
            stopOrderId = if (o.isNull("stopId")) null else o.optString("stopId").ifEmpty { null },
            stopPrice = o.dec("stopPrice"),
        )
    }
}

/** Uzavřený obchod bota (pro záložku Obchody). */
data class ClosedTrade(
    val base: String,
    val quote: String,
    val size: BigDecimal?,
    val entryPrice: BigDecimal?,
    val exitPrice: BigDecimal?,
    val cost: BigDecimal?,
    val proceeds: BigDecimal?,   // null = výsledek se nepodařilo zjistit
    val reason: String,
    val openedAt: Long,
    val closedAt: Long,
) {
    val pnl: BigDecimal? get() = if (proceeds != null && cost != null) proceeds - cost else null
    val pnlPct: BigDecimal? get() = if (proceeds != null && cost != null) Bot.pctChange(cost, proceeds) else null

    fun toJson(): JSONObject = JSONObject()
        .put("base", base).put("quote", quote)
        .put("size", size?.plain() ?: JSONObject.NULL)
        .put("entry", entryPrice?.plain() ?: JSONObject.NULL)
        .put("exit", exitPrice?.plain() ?: JSONObject.NULL)
        .put("cost", cost?.plain() ?: JSONObject.NULL)
        .put("proceeds", proceeds?.plain() ?: JSONObject.NULL)
        .put("reason", reason).put("openedAt", openedAt).put("closedAt", closedAt)

    companion object {
        fun fromJson(o: JSONObject) = ClosedTrade(
            base = o.getString("base"),
            quote = o.optString("quote", "USDT"),
            size = o.dec("size"),
            entryPrice = o.dec("entry"),
            exitPrice = o.dec("exit"),
            cost = o.dec("cost"),
            proceeds = o.dec("proceeds"),
            reason = o.optString("reason"),
            openedAt = o.optLong("openedAt"),
            closedAt = o.optLong("closedAt"),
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
    private val LOG_SELL = Regex("""^PRODÁNO (\S+) \((.*)\) za (-?[\d.]+) (\S+) → ([+-]?[\d.]+) \S+""")

    private var store: SecureStore? = null
    private val mutex = Mutex()
    private var symbolsCache: Map<String, SymbolInfo> = emptyMap()
    private var symbolsRegion = ""
    private val cooldowns = HashMap<String, Long>()
    private val stopRetryAt = HashMap<String, Long>() // po neúspěchu zkusit stop znovu nejdřív za 10 min

    var running by mutableStateOf(false)
    var config by mutableStateOf(BotConfig())
        private set
    var positions by mutableStateOf<List<BotPosition>>(emptyList())
        private set
    var gainers by mutableStateOf<List<Ticker>>(emptyList())
        private set
    var log by mutableStateOf<List<LogEntry>>(emptyList())
        private set
    var trades by mutableStateOf<List<ClosedTrade>>(emptyList())
        private set
    var lastCheck by mutableStateOf(0L)
        private set
    var realizedPnl by mutableStateOf(BigDecimal.ZERO)
        private set
    /** Zisk/ztráta otevřených pozic podle poslední ceny (null = zatím nespočítáno). */
    var unrealizedPnl by mutableStateOf<BigDecimal?>(null)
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
        try {
            val saved = s.getPlain("botTrades")
            if (saved != null) {
                val arr = JSONArray(saved)
                trades = (0 until arr.length()).map { i -> ClosedTrade.fromJson(arr.getJSONObject(i)) }
            } else {
                // První spuštění nové verze: dřívější prodeje dohledáme v deníku
                trades = log.mapNotNull { e -> tradeFromLog(e) }
                saveTrades()
            }
        } catch (e: Exception) {
            trades = emptyList()
        }
    }

    private fun tradeFromLog(e: LogEntry): ClosedTrade? {
        val m = LOG_SELL.find(e.text) ?: return null
        val proceeds = m.groupValues[3].toDec() ?: return null
        val pnl = m.groupValues[5].toDec() ?: return null
        return ClosedTrade(
            base = m.groupValues[1], quote = m.groupValues[4], size = null, entryPrice = null, exitPrice = null,
            cost = proceeds - pnl, proceeds = proceeds, reason = m.groupValues[2], openedAt = 0L, closedAt = e.time,
        )
    }

    private fun savePositions() {
        val arr = JSONArray()
        positions.forEach { arr.put(it.toJson()) }
        store?.putPlain("botPositions", arr.toString())
    }

    private fun saveTrades() {
        val arr = JSONArray()
        trades.forEach { arr.put(it.toJson()) }
        store?.putPlain("botTrades", arr.toString())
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

    // ---------- Export pro sdílení ----------

    fun tradesCsv(): String {
        val sb = StringBuilder("uzavreno;coin;mena;mnozstvi;nakup_cena;prodej_cena;vlozeno;ziskano;vysledek;vysledek_pct;duvod;otevreno\n")
        fun d(x: BigDecimal?) = x?.plain() ?: ""
        trades.forEach { t ->
            sb.append(fmtTime(t.closedAt)).append(';').append(t.base).append(';').append(t.quote).append(';')
                .append(d(t.size)).append(';').append(d(t.entryPrice)).append(';').append(d(t.exitPrice)).append(';')
                .append(d(t.cost)).append(';').append(d(t.proceeds)).append(';').append(d(t.pnl)).append(';')
                .append(t.pnlPct?.setScale(2, RoundingMode.HALF_UP)?.toPlainString() ?: "").append(';')
                .append(t.reason.replace(';', ',')).append(';').append(fmtTime(t.openedAt)).append('\n')
        }
        return sb.toString()
    }

    fun logText(): String = log.joinToString("\n") { "${fmtTime(it.time)}  ${it.text}" }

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

            // 1) Pozice: každou zvlášť, aby chyba u jedné nezablokovala ostatní
            for (p in positions) {
                try {
                    handlePosition(api, p, tickers, cfg)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    addLog("${p.base}: chyba – ${e.message}", dedupe = true)
                }
            }
            unrealizedPnl = positions.fold(BigDecimal.ZERO) { acc, p ->
                val last = tickers[p.symbol]?.last ?: return@fold acc
                acc + p.size.multiply(last) - p.cost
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

    private suspend fun handlePosition(api: KucoinApi, p0: BotPosition, tickers: Map<String, Ticker>, cfg: BotConfig) {
        var p = p0
        // a) Spustil se mezitím stop loss na burze?
        val stopId = p.stopOrderId
        if (stopId != null && stopId !in api.activeStopOrderIds(p.symbol)) {
            if (closeIfSoldOnExchange(api, p, "stop loss na burze")) return
            addLog("${p.base}: stop loss na burze zmizel (zrušený ručně?) – zadávám ho znovu.")
            p = replacePosition(p.copy(stopOrderId = null, stopPrice = null))
        }

        // b) Take profit / záložní stop loss z telefonu
        val last = tickers[p.symbol]?.last
        if (last != null) {
            val pct = pctChange(p.entryPrice, last)
            val pctTxt = pct.setScale(1, RoundingMode.HALF_UP).toPlainString()
            if (pct >= cfg.takeProfitPct) {
                sellInternal(api, p, "zisk $pctTxt %")
                return
            } else if (pct <= cfg.stopLossPct.negate()) {
                sellInternal(api, p, "stop loss $pctTxt %")
                return
            }
        }

        // c) Pozice bez stopu na burze (starší nákupy nebo když zadání selhalo) – doplníme
        if (p.stopOrderId == null) placeStop(api, p)
    }

    /** Zadá stop loss na burzu. Při chybě jen zapíše do deníku a zkusí to při další kontrole. */
    private suspend fun placeStop(api: KucoinApi, p: BotPosition) {
        val info = symbolsCache[p.symbol] ?: return
        if ((stopRetryAt[p.symbol] ?: 0L) > System.currentTimeMillis()) return
        stopRetryAt[p.symbol] = System.currentTimeMillis() + 10 * 60_000L
        val stopPrice = p.entryPrice
            .multiply(BigDecimal.ONE - config.stopLossPct.movePointLeft(2))
            .roundDown(info.priceIncrement)
        val avail = api.accounts().filter { it.currency == p.base }.fold(BigDecimal.ZERO) { a, b -> a + b.available }
        val size = p.size.min(avail).roundDown(info.baseIncrement)
        if (stopPrice.signum() <= 0 || size.signum() <= 0 || size < info.baseMinSize) {
            addLog("${p.base}: stop loss na burzu nejde zadat (volných ${fmt(avail)}).", dedupe = true)
            return
        }
        try {
            val id = api.placeStopLoss(p.symbol, size.plain(), stopPrice.plain())
            replacePosition(p.copy(stopOrderId = id, stopPrice = stopPrice))
            stopRetryAt.remove(p.symbol)
            addLog("${p.base}: stop loss na burze @ ${fmt(stopPrice)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("${p.base}: stop loss na burzu se nepodařilo zadat – ${e.message}. Zkusím to za 10 min, do té doby hlídá telefon.")
        }
    }

    /**
     * Zjistí z historie obchodů, jestli už coin prodal někdo jiný (stop na burze, ručně).
     * Pokud ano, zapíše obchod a pozici odebere.
     */
    private suspend fun closeIfSoldOnExchange(api: KucoinApi, p: BotPosition, reason: String): Boolean {
        val since = p.openedAt - 5 * 60_000L
        val sells = api.fills(p.symbol).filter { it.side == "sell" && it.createdAt >= since }
        val sold = sells.fold(BigDecimal.ZERO) { a, f -> a + (f.size ?: BigDecimal.ZERO) }
        if (sold < p.size.multiply(BigDecimal("0.9"))) return false
        val funds = sells.fold(BigDecimal.ZERO) { a, f -> a + (f.funds ?: BigDecimal.ZERO) }
        val fees = sells.filter { it.feeCurrency == p.quote }.fold(BigDecimal.ZERO) { a, f -> a + (f.fee ?: BigDecimal.ZERO) }
        val exit = if (sold.signum() > 0) funds.divide(sold, 12, RoundingMode.HALF_UP) else null
        finishTrade(p, reason, funds - fees, exit)
        return true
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
        val pos = BotPosition(g.symbol, info.base, info.quote, size, entry, cost, System.currentTimeMillis())
        positions = positions + pos
        savePositions()
        addLog("KOUPENO ${info.base} za ${fmt(cost)} ${info.quote} @ ${fmt(entry)} (24 h ${fmtPct(g.changeRate)})")
        placeStop(api, pos)
        return true
    }

    private suspend fun sellInternal(api: KucoinApi, p: BotPosition, reason: String) {
        val info = symbolsCache[p.symbol]
        if (info == null) {
            addLog("Pár ${p.symbol} už nejde obchodovat – pozice odebrána, zkontroluj účet.")
            removePosition(p)
            return
        }
        // Nejdřív zrušit stop na burze, jinak by mohl prodat podruhé
        val stopId = p.stopOrderId
        if (stopId != null) {
            try {
                api.cancelStopOrder(stopId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Stop se možná právě spustil – ověříme
                if (closeIfSoldOnExchange(api, p, "stop loss na burze")) return
            }
            delay(500)
        }
        val avail = api.accounts().filter { it.currency == p.base }
            .fold(BigDecimal.ZERO) { a, b -> a + b.available }
        val size = p.size.min(avail).roundDown(info.baseIncrement)
        if (size.signum() == 0 || size < info.baseMinSize) {
            delay(2000)
            if (closeIfSoldOnExchange(api, p, "stop loss na burze")) return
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
        val proceeds = detail?.dealFunds?.takeIf { it.signum() > 0 }
        val exit = detail?.dealSize?.takeIf { it.signum() > 0 }?.let { proceeds?.divide(it, 12, RoundingMode.HALF_UP) }
        finishTrade(p, reason, proceeds, exit)
    }

    /** Společné ukončení pozice: odebrat, pauza, zapsat výsledek a obchod. */
    private fun finishTrade(p: BotPosition, reason: String, proceeds: BigDecimal?, exitPrice: BigDecimal?) {
        removePosition(p)
        cooldowns[p.symbol] = System.currentTimeMillis() + config.cooldownHours * 3_600_000L
        saveCooldowns()

        trades = (listOf(
            ClosedTrade(p.base, p.quote, p.size, p.entryPrice, exitPrice, p.cost, proceeds, reason, p.openedAt, System.currentTimeMillis())
        ) + trades).take(500)
        saveTrades()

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

    private fun replacePosition(p: BotPosition): BotPosition {
        positions = positions.map { if (it.symbol == p.symbol) p else it }
        savePositions()
        return p
    }

    private fun removePosition(p: BotPosition) {
        positions = positions.filter { it.symbol != p.symbol }
        savePositions()
    }

    private suspend fun ensureSymbols(api: KucoinApi, s: SecureStore) {
        if (symbolsCache.isEmpty()) {
            symbolsCache = api.symbols().associateBy { it.symbol }
            symbolsRegion = s.getPlain("region") ?: "EU"
        }
    }

    /** Ruční prodej pozice z obrazovky bota. */
    suspend fun manualSell(context: Context, p0: BotPosition) = mutex.withLock {
        init(context)
        val s = store ?: return@withLock
        val api = createApi(s)
        // Použijeme aktuální stav pozice (mohl se mezitím změnit stop)
        val p = positions.firstOrNull { it.symbol == p0.symbol } ?: return@withLock
        try {
            ensureSymbols(api, s)
            sellInternal(api, p, "ručně")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("Ruční prodej ${p.base} selhal: ${e.message}")
            throw e
        }
    }

    /**
     * Přestane pozici hlídat bez prodeje (např. když jsi coin prodal sám v aplikaci KuCoin).
     * Zruší i její stop loss na burze, aby později nečekaně neprodal.
     */
    suspend fun forgetPosition(context: Context, p0: BotPosition) = mutex.withLock {
        init(context)
        val s = store ?: return@withLock
        val p = positions.firstOrNull { it.symbol == p0.symbol } ?: return@withLock
        val stopId = p.stopOrderId
        if (stopId != null) {
            try {
                createApi(s).cancelStopOrder(stopId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                addLog("${p.base}: stop loss na burze se nepodařilo zrušit – zkontroluj ho v KuCoinu.")
            }
        }
        removePosition(p)
        addLog("Pozice ${p.base} odebrána z hlídání (bez prodeje).")
    }
}
