package cz.kryptoobchod

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class KucoinException(message: String, val code: String = "") : Exception(message)

/** Poznámka, kterou bot dává svým stop příkazům, aby je odlišil od tvých. */
const val BOT_STOP_REMARK = "bot-sl"

data class Credentials(val key: String, val secret: String, val passphrase: String)

data class OrderDetail(
    val dealSize: BigDecimal,
    val dealFunds: BigDecimal,
    val active: Boolean = false,
    val createdAt: Long = 0L,
    val fee: BigDecimal = BigDecimal.ZERO,
    val feeCurrency: String = "",
)

/** Stop příkaz, který na burze čeká na spuštění. */
data class StopOrderInfo(val id: String, val clientOid: String, val symbol: String, val remark: String)

/**
 * Klient pro KuCoin REST API (spot).
 * EU účty: https://api.kucoin.eu, ostatní: https://api.kucoin.com
 */
class KucoinApi(private val baseUrl: String, private val creds: Credentials?) {

    companion object {
        private val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        private val JSON_TYPE = "application/json".toMediaType()
        private val timeOffsets = ConcurrentHashMap<String, Long>()
    }

    private fun hmacBase64(secret: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return Base64.encodeToString(mac.doFinal(data.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Rozdíl mezi časem serveru a telefonu (KuCoin odmítá požadavky s odchylkou > 5 s). */
    private fun serverOffset(): Long = timeOffsets[baseUrl] ?: try {
        val t0 = System.currentTimeMillis()
        val txt = http.newCall(Request.Builder().url("$baseUrl/api/v1/timestamp").build())
            .execute().use { it.body?.string().orEmpty() }
        val t1 = System.currentTimeMillis()
        val server = JSONObject(txt).getLong("data")
        val off = server - (t0 + t1) / 2
        timeOffsets[baseUrl] = off
        off
    } catch (e: Exception) {
        0L
    }

    private suspend fun call(
        method: String,
        path: String,
        body: JSONObject? = null,
        auth: Boolean = false,
    ): Any? = withContext(Dispatchers.IO) {
        val bodyStr = body?.toString() ?: ""
        val builder = Request.Builder().url(baseUrl + path)
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            "POST" -> builder.post(bodyStr.toRequestBody(JSON_TYPE))
            else -> throw IllegalArgumentException(method)
        }
        if (auth) {
            val c = creds ?: throw KucoinException("Chybí API klíče – zadej je v Nastavení.")
            val ts = (System.currentTimeMillis() + serverOffset()).toString()
            builder
                .header("KC-API-KEY", c.key)
                .header("KC-API-SIGN", hmacBase64(c.secret, ts + method + path + bodyStr))
                .header("KC-API-TIMESTAMP", ts)
                .header("KC-API-PASSPHRASE", hmacBase64(c.secret, c.passphrase))
                .header("KC-API-KEY-VERSION", "2")
        }

        val (httpCode, text) = try {
            http.newCall(builder.build()).execute().use { r -> r.code to r.body?.string().orEmpty() }
        } catch (e: IOException) {
            throw KucoinException("Chyba sítě – zkontroluj připojení k internetu.")
        }
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw KucoinException("Neočekávaná odpověď serveru (HTTP $httpCode).")
        }
        val code = json.optString("code")
        if (code != "200000") throw KucoinException(explain(code, json.optString("msg")), code)
        if (json.isNull("data")) null else json.get("data")
    }

    private fun explain(code: String, msg: String): String = when (code) {
        "400001", "400003" -> "Neplatný API klíč. Zkontroluj klíč a zvolený region (EU / Global) v Nastavení."
        "400002" -> "Čas v telefonu nesouhlasí. Zapni automatické nastavení času."
        "400004" -> "Neplatná passphrase (heslo, které jsi zadal při tvorbě API klíče)."
        "400005" -> "Neplatný podpis – nejspíš je špatně zadaný API Secret."
        "400006" -> "Tvoje IP adresa není povolená u tohoto API klíče."
        "400007" -> "API klíč nemá potřebné oprávnění (zapni u klíče Spot Trading)."
        "200004" -> "Na účtu není dost prostředků."
        "429000" -> "Příliš mnoho požadavků, zkus to za chvíli."
        "600004" -> "Tento pár KuCoin ve tvém regionu neumožňuje obchodovat."
        else -> "KuCoin: $msg ($code)"
    }

    // ---------- Veřejná data ----------

    suspend fun symbols(): List<SymbolInfo> {
        val arr = call("GET", "/api/v2/symbols") as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            if (!o.optBoolean("enableTrading", true)) return@mapNotNull null
            SymbolInfo(
                symbol = o.getString("symbol"),
                base = o.getString("baseCurrency"),
                quote = o.getString("quoteCurrency"),
                baseMinSize = o.dec("baseMinSize") ?: BigDecimal.ZERO,
                baseIncrement = o.dec("baseIncrement") ?: BigDecimal.ZERO,
                quoteIncrement = o.dec("quoteIncrement") ?: BigDecimal.ZERO,
                priceIncrement = o.dec("priceIncrement") ?: BigDecimal.ZERO,
                minFunds = o.dec("minFunds"),
            )
        }
    }

    suspend fun allTickers(): Map<String, Ticker> {
        val data = call("GET", "/api/v1/market/allTickers") as? JSONObject ?: return emptyMap()
        val arr = data.optJSONArray("ticker") ?: return emptyMap()
        val result = HashMap<String, Ticker>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val s = o.getString("symbol")
            result[s] = Ticker(s, o.dec("last"), o.dec("changeRate"), o.dec("high"), o.dec("low"), o.dec("volValue"))
        }
        return result
    }

    suspend fun candles(symbol: String, type: String): List<Candle> {
        val arr = call("GET", "/api/v1/market/candles?type=$type&symbol=${enc(symbol)}") as? JSONArray
            ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val c = arr.getJSONArray(i)
            Candle(time = c.getString(0).toLong(), close = c.getString(2).toDouble())
        }.sortedBy { it.time }.takeLast(120)
    }

    // ---------- Účet a obchodování (vyžaduje API klíč) ----------

    suspend fun accounts(): List<Balance> {
        val arr = call("GET", "/api/v1/accounts?type=trade", auth = true) as? JSONArray ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Balance(
                currency = o.getString("currency"),
                balance = o.dec("balance") ?: BigDecimal.ZERO,
                available = o.dec("available") ?: BigDecimal.ZERO,
                holds = o.dec("holds") ?: BigDecimal.ZERO,
            )
        }.filter { it.balance.signum() > 0 }.sortedBy { it.currency }
    }

    suspend fun placeOrder(p: PreparedOrder): String {
        val body = JSONObject()
            .put("clientOid", UUID.randomUUID().toString().replace("-", ""))
            .put("side", p.side)
            .put("symbol", p.symbol)
            .put("type", p.type)
        p.size?.let { body.put("size", it) }
        p.funds?.let { body.put("funds", it) }
        p.price?.let { body.put("price", it) }
        val data = call("POST", "/api/v1/hf/orders", body, auth = true) as? JSONObject
        return data?.optString("orderId").orEmpty()
    }

    suspend fun orderDetail(orderId: String, symbol: String): OrderDetail {
        val o = call("GET", "/api/v1/hf/orders/${enc(orderId)}?symbol=${enc(symbol)}", auth = true) as? JSONObject
            ?: throw KucoinException("Příkaz nenalezen.")
        return OrderDetail(
            dealSize = o.dec("dealSize") ?: BigDecimal.ZERO,
            dealFunds = o.dec("dealFunds") ?: BigDecimal.ZERO,
            active = o.optBoolean("active", false),
            createdAt = o.optLong("createdAt"),
            fee = o.dec("fee") ?: BigDecimal.ZERO,
            feeCurrency = o.optString("feeCurrency"),
        )
    }

    suspend fun activeOrders(symbol: String): List<OpenOrder> {
        val arr = call("GET", "/api/v1/hf/orders/active?symbol=${enc(symbol)}", auth = true) as? JSONArray
            ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            OpenOrder(
                id = o.getString("id"),
                symbol = o.optString("symbol"),
                side = o.optString("side"),
                type = o.optString("type"),
                price = o.dec("price"),
                size = o.dec("size"),
                dealSize = o.dec("dealSize"),
                createdAt = o.optLong("createdAt"),
            )
        }
    }

    suspend fun cancelOrder(orderId: String, symbol: String) {
        call("DELETE", "/api/v1/hf/orders/${enc(orderId)}?symbol=${enc(symbol)}", auth = true)
    }

    // ---------- Stop příkazy (leží na burze, fungují i s vypnutým telefonem) ----------

    /**
     * Zadá na burze tržní prodej, který se spustí, když cena klesne na [stopPrice] nebo níž.
     * [clientOid] si určuje bot sám – podle něj stop později pozná (ID od burzy v seznamu nesedí).
     */
    suspend fun placeStopLoss(symbol: String, size: String, stopPrice: String, clientOid: String): String {
        val body = JSONObject()
            .put("clientOid", clientOid)
            .put("side", "sell")
            .put("symbol", symbol)
            .put("type", "market")
            .put("stop", "loss")
            .put("stopPrice", stopPrice)
            .put("size", size)
            .put("tradeType", "TRADE")
            .put("remark", BOT_STOP_REMARK)
        val data = call("POST", "/api/v1/stop-order", body, auth = true) as? JSONObject
        return data?.optString("orderId").orEmpty()
    }

    suspend fun cancelStopByClientOid(clientOid: String, symbol: String) {
        call("DELETE", "/api/v1/stop-order/cancelOrderByClientOid?clientOid=${enc(clientOid)}&symbol=${enc(symbol)}", auth = true)
    }

    suspend fun cancelStopOrder(orderId: String) {
        call("DELETE", "/api/v1/stop-order/${enc(orderId)}", auth = true)
    }

    /** Stop příkazy, které se ještě nespustily (pro jeden pár, nebo všechny). */
    suspend fun activeStopOrders(symbol: String? = null): List<StopOrderInfo> {
        val result = ArrayList<StopOrderInfo>()
        var page = 1
        while (page <= 5) {
            val q = (if (symbol != null) "symbol=${enc(symbol)}&" else "") + "pageSize=50&currentPage=$page"
            val data = call("GET", "/api/v1/stop-order?$q", auth = true) as? JSONObject ?: break
            val arr = data.optJSONArray("items") ?: break
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result += StopOrderInfo(
                    id = o.optString("id"),
                    clientOid = o.optString("clientOid"),
                    symbol = o.optString("symbol"),
                    remark = o.optString("remark"),
                )
            }
            if (page >= data.optInt("totalPage", 1)) break
            page++
        }
        return result
    }

    suspend fun fills(symbol: String): List<Fill> {
        val data = call("GET", "/api/v1/hf/fills?symbol=${enc(symbol)}&limit=20", auth = true) as? JSONObject
            ?: return emptyList()
        val arr = data.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Fill(
                side = o.optString("side"),
                price = o.dec("price"),
                size = o.dec("size"),
                funds = o.dec("funds"),
                fee = o.dec("fee"),
                feeCurrency = o.optString("feeCurrency"),
                createdAt = o.optLong("createdAt"),
            )
        }
    }
}
