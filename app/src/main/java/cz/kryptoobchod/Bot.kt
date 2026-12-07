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
import java.util.UUID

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
    val stopOrderId: String? = null,   // stop loss ležící na burze (ID od burzy)
    val stopPrice: BigDecimal? = null,
    val stopClientOid: String? = null, // naše vlastní ID stopu – podle něj ho bot pozná
    val openedAtServer: Long = 0L,     // čas nákupu podle burzy (pro dohledání prodeje)
) {
    val hasStop: Boolean get() = stopOrderId != null || stopClientOid != null

    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol).put("base", base).put("quote", quote)
        .put("size", size.plain()).put("entry", entryPrice.plain())
        .put("cost", cost.plain()).put("openedAt", openedAt)
        .put("stopId", stopOrderId ?: JSONObject.NULL)
        .put("stopPrice", stopPrice?.plain() ?: JSONObject.NULL)
        .put("stopCoid", stopClientOid ?: JSONObject.NULL)
        .put("openedSrv", openedAtServer)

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
            stopClientOid = if (o.isNull("stopCoid")) null else o.optString("stopCoid").ifEmpty { null },
            openedAtServer = o.optLong("openedSrv"),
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
    private val restricted = HashMap<String, Long>()  // páry nedostupné v regionu (600004) -> do kdy přeskočit
    private var reconciled = false                    // úklid starých stop příkazů po spuštění
    private var guardLoggedUntil = 0L

    /** Pojistka: po tolika stop lossech za hodinu bot hodinu nic nekupuje. */
    private const val GUARD_STOPS = 3
    private const val GUARD_WINDOW_MS = 60 * 60_000L

    /** Volá BotService při spuštění: při první kontrole se uklidí osiřelé stop příkazy. */
    fun markStarted() {
        reconciled = false
    }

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

    /** Smaže historii obchodů a součet výsledků (např. po chybných záznamech verze 1.1). */
    fun clearTrades() {
        trades = emptyList()
        saveTrades()
        realizedPnl = BigDecimal.ZERO
        store?.putPlain("botPnl", "0")
        addLog("Historie obchodů smazána.")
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

            // 0) Po spuštění zrušit stop příkazy bota, které nepatří k žádné hlídané pozici
            if (!reconciled) {
                reconcileStops(api)
                reconciled = true
            }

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
            val guardUntil = stopGuardUntil()
            if (guardUntil > System.currentTimeMillis()) {
                if (guardLoggedUntil != guardUntil) {
                    guardLoggedUntil = guardUntil
                    addLog("Pojistka: $GUARD_STOPS stop lossy za hodinu – nové nákupy pozastaveny do ${fmtTime(guardUntil)}.")
                }
            } else if (positions.size < cfg.maxPositions) {
                val now = System.currentTimeMillis()
                val candidates = gainers.filter { g ->
                    positions.none { it.symbol == g.symbol } && (cooldowns[g.symbol] ?: 0L) < now &&
                        (restricted[g.symbol] ?: 0L) < now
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
                        try {
                            if (buyInternal(api, g)) free -= cfg.amount
                        } catch (e: KucoinException) {
                            if (e.code == "600004") {
                                restricted[g.symbol] = now + 24 * 3_600_000L
                                addLog("${g.symbol.substringBefore("-")}: ve tvém regionu nejde obchodovat – 24 h ho přeskakuji.")
                                continue
                            }
                            throw e
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("Chyba: ${e.message}", dedupe = true)
        }
    }

    /** Do kdy platí pojistka po sérii stop lossů (0 = neplatí). */
    private fun stopGuardUntil(): Long {
        val now = System.currentTimeMillis()
        val recent = trades.filter { it.reason.startsWith("stop loss") && it.closedAt > now - GUARD_WINDOW_MS }
        if (recent.size < GUARD_STOPS) return 0L
        return recent.maxOf { it.closedAt } + GUARD_WINDOW_MS
    }

    private suspend fun reconcileStops(api: KucoinApi) {
        val mine = positions.mapNotNull { it.stopClientOid }.toSet()
        val stray = api.activeStopOrders().filter { it.remark == BOT_STOP_REMARK && it.clientOid !in mine }
        for (st in stray) {
            try {
                api.cancelStopOrder(st.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                api.cancelStopByClientOid(st.clientOid, st.symbol)
            }
        }
        if (stray.isNotEmpty()) addLog("Úklid: zrušeno ${stray.size} starých stop příkazů bota na burze.")
    }

    private suspend fun balanceOf(api: KucoinApi, currency: String, availableOnly: Boolean): BigDecimal =
        api.accounts().filter { it.currency == currency }
            .fold(BigDecimal.ZERO) { a, b -> a + if (availableOnly) b.available else b.balance }

    private suspend fun cancelStop(api: KucoinApi, st: StopOrderInfo) {
        try {
            api.cancelStopByClientOid(st.clientOid, st.symbol)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            api.cancelStopOrder(st.id)
        }
    }

    private suspend fun handlePosition(api: KucoinApi, p0: BotPosition, tickers: Map<String, Ticker>, cfg: BotConfig) {
        var p = p0
        // a) Stop příkazy na burze pro tento pár
        val stops = api.activeStopOrders(p.symbol).filter { it.remark == BOT_STOP_REMARK }
        val myStop = p.stopClientOid?.let { c -> stops.firstOrNull { it.clientOid == c } }
        // Starší nebo zdvojené stopy bota (i z verze 1.1, kterou bot nepoznal) zrušíme
        for (st in stops) if (st != myStop) cancelStop(api, st)

        if (p.hasStop && myStop == null) {
            // Náš stop už nečeká. Prodal se coin opravdu? Rozhoduje zůstatek na účtu.
            val held = balanceOf(api, p.base, availableOnly = false)
            if (held < p.size.multiply(BigDecimal("0.5"))) {
                closeFromFills(api, p, "stop loss na burze")
                return
            }
            p = replacePosition(p.copy(stopOrderId = null, stopPrice = null, stopClientOid = null))
            stopRetryAt.remove(p.symbol) // coin je na účtu bez ochrany – stop zadat hned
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

        // c) Pozice bez stopu na burze – doplníme
        if (!p.hasStop) placeStop(api, p)
    }

    /** Zadá stop loss na burzu. Při chybě jen zapíše do deníku a zkusí to znovu za 10 min. */
    private suspend fun placeStop(api: KucoinApi, p: BotPosition) {
        val info = symbolsCache[p.symbol] ?: return
        if ((stopRetryAt[p.symbol] ?: 0L) > System.currentTimeMillis()) return
        stopRetryAt[p.symbol] = System.currentTimeMillis() + 10 * 60_000L
        val stopPrice = p.entryPrice
            .multiply(BigDecimal.ONE - config.stopLossPct.movePointLeft(2))
            .roundDown(info.priceIncrement)
        val avail = balanceOf(api, p.base, availableOnly = true)
        val size = p.size.min(avail).roundDown(info.baseIncrement)
        if (stopPrice.signum() <= 0 || size.signum() <= 0 || size < info.baseMinSize) {
            addLog("${p.base}: stop loss na burzu nejde zadat (volných ${fmt(avail)}).", dedupe = true)
            return
        }
        val coid = "botsl" + UUID.randomUUID().toString().replace("-", "").take(30)
        try {
            val id = api.placeStopLoss(p.symbol, size.plain(), stopPrice.plain(), coid)
            replacePosition(p.copy(stopOrderId = id.ifEmpty { null }, stopPrice = stopPrice, stopClientOid = coid))
            stopRetryAt.remove(p.symbol)
            addLog("${p.base}: stop loss na burze @ ${fmt(stopPrice)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("${p.base}: stop loss na burzu se nepodařilo zadat – ${e.message}. Zkusím to za 10 min, do té doby hlídá telefon.")
        }
    }

    /**
     * Coin už prodal někdo jiný (stop na burze). Výsledek dohledá v historii obchodů –
     * počítá jen prodeje PO nákupu této pozice a nejvýš její množství.
     */
    private suspend fun closeFromFills(api: KucoinApi, p: BotPosition, reason: String) {
        val since = if (p.openedAtServer > 0) p.openedAtServer else p.openedAt
        val sells = try {
            api.fills(p.symbol).filter { it.side == "sell" && it.createdAt > since }.sortedBy { it.createdAt }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        var remaining = p.size
        var sold = BigDecimal.ZERO
        var funds = BigDecimal.ZERO
        for (f in sells) {
            val sz = f.size ?: continue
            if (remaining.signum() <= 0 || sz.signum() <= 0) break
            val take = sz.min(remaining)
            val ratio = take.divide(sz, 12, RoundingMode.HALF_UP)
            var part = (f.funds ?: BigDecimal.ZERO).multiply(ratio)
            if (f.feeCurrency == p.quote) part -= (f.fee ?: BigDecimal.ZERO).multiply(ratio)
            funds += part
            sold += take
            remaining -= take
        }
        if (sold < p.size.multiply(BigDecimal("0.9"))) {
            finishTrade(p, reason, null, null) // prodáno, ale výsledek nejde spolehlivě zjistit
        } else {
            finishTrade(p, reason, funds, funds.divide(sold, 12, RoundingMode.HALF_UP))
        }
    }

    /** Počká, až burza příkaz dokončí (až ~9 s), a vrátí jeho výsledek. */
    private suspend fun waitDetail(api: KucoinApi, orderId: String, symbol: String): OrderDetail? {
        if (orderId.isEmpty()) return null
        var last: OrderDetail? = null
        for (wait in longArrayOf(1000, 1500, 2500, 4000)) {
            delay(wait)
            try {
                val d = api.orderDetail(orderId, symbol)
                last = d
                if (!d.active && d.dealSize.signum() > 0) return d
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // zkusíme znovu
            }
        }
        return last
    }

    private suspend fun buyInternal(api: KucoinApi, g: Ticker): Boolean {
        val cfg = config
        val info = symbolsCache[g.symbol] ?: return false
        val funds = cfg.amount.roundDown(info.quoteIncrement)
        val minFunds = info.minFunds
        if (minFunds != null && funds < minFunds) return false
        // Musí zbýt dost na stop loss: množství i hodnota při stop ceně nad minimem burzy
        val lastPx = g.last
        if (lastPx != null && lastPx.signum() > 0) {
            val estSize = funds.divide(lastPx, 12, RoundingMode.DOWN).multiply(BigDecimal("0.995"))
            val atStop = funds.multiply(BigDecimal.ONE - cfg.stopLossPct.movePointLeft(2))
            if (estSize < info.baseMinSize || (minFunds != null && atStop < minFunds)) {
                addLog("${info.base}: částka ${cfg.amount.plain()} je na tento coin moc malá (nešel by stop loss) – přeskakuji.", dedupe = true)
                return false
            }
        }

        val orderId = api.placeOrder(
            PreparedOrder(g.symbol, "buy", "market", size = null, funds = funds.plain(), price = null, summary = "", warning = null)
        )
        val detail = waitDetail(api, orderId, g.symbol)
        val last = g.last ?: BigDecimal.ONE
        var size = detail?.dealSize?.takeIf { it.signum() > 0 }
            ?: funds.divide(last, 12, RoundingMode.DOWN).roundDown(info.baseIncrement)
        var cost = detail?.dealFunds?.takeIf { it.signum() > 0 } ?: funds
        // Poplatek patří do nákladů (v USDT), případně snižuje koupené množství (v coinu)
        if (detail != null && detail.fee.signum() > 0) {
            when (detail.feeCurrency) {
                info.quote -> cost += detail.fee
                info.base -> size -= detail.fee
            }
        }
        if (size.signum() <= 0) {
            addLog("Nákup ${info.base} se neprovedl.")
            return false
        }
        val entry = cost.divide(size, 12, RoundingMode.HALF_UP)
        val pos = BotPosition(
            g.symbol, info.base, info.quote, size, entry, cost, System.currentTimeMillis(),
            openedAtServer = detail?.createdAt ?: 0L,
        )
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
        // Nejdřív zrušit všechny stopy bota na tomto páru, jinak by prodaly podruhé nebo blokovaly coiny
        val stops = api.activeStopOrders(p.symbol).filter { it.remark == BOT_STOP_REMARK }
        for (st in stops) cancelStop(api, st)
        if (p.hasStop && stops.none { it.clientOid == p.stopClientOid }) {
            // Náš stop už nečekal – mohl se právě spustit
            val held = balanceOf(api, p.base, availableOnly = false)
            if (held < p.size.multiply(BigDecimal("0.5"))) {
                closeFromFills(api, p, "stop loss na burze")
                return
            }
        }
        // Počkat, až se coiny po zrušení stopu uvolní
        var avail = BigDecimal.ZERO
        for (attempt in 0 until 4) {
            if (attempt > 0 || stops.isNotEmpty()) delay(750)
            avail = balanceOf(api, p.base, availableOnly = true)
            if (avail >= p.size.multiply(BigDecimal("0.98"))) break
        }
        val size = p.size.min(avail).roundDown(info.baseIncrement)
        if (size.signum() == 0 || size < info.baseMinSize) {
            val held = balanceOf(api, p.base, availableOnly = false)
            if (held < p.size.multiply(BigDecimal("0.5"))) {
                closeFromFills(api, p, "stop loss na burze")
            } else {
                // Coiny tu jsou, jen zablokované – pozici NEODEBÍRÁME, zkusí se to znovu
                addLog("${p.base}: coiny jsou zatím blokované (volných ${fmt(avail)}), prodej zkusím znovu.", dedupe = true)
                replacePosition(p.copy(stopOrderId = null, stopPrice = null, stopClientOid = null))
            }
            return
        }
        val orderId = api.placeOrder(
            PreparedOrder(p.symbol, "sell", "market", size = size.plain(), funds = null, price = null, summary = "", warning = null)
        )
        val detail = waitDetail(api, orderId, p.symbol)
        val gross = detail?.dealFunds?.takeIf { it.signum() > 0 }
        val exit = detail?.dealSize?.takeIf { it.signum() > 0 }?.let { gross?.divide(it, 12, RoundingMode.HALF_UP) }
        // Výsledek po poplatku
        val proceeds = if (gross != null && detail.feeCurrency == p.quote) gross - detail.fee else gross
        if (size < p.size.multiply(BigDecimal("0.98"))) {
            addLog("${p.base}: prodáno jen ${fmt(size)} z ${fmt(p.size)} – zbytek zkontroluj v KuCoinu.")
        }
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
        try {
            val api = createApi(s)
            api.activeStopOrders(p.symbol).filter { it.remark == BOT_STOP_REMARK }.forEach { cancelStop(api, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("${p.base}: stop loss na burze se nepodařilo zrušit – zkontroluj ho v KuCoinu.")
        }
        removePosition(p)
        addLog("Pozice ${p.base} odebrána z hlídání (bez prodeje).")
    }
}
