package cz.kryptoobchod

import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SymbolInfo(
    val symbol: String,
    val base: String,
    val quote: String,
    val baseMinSize: BigDecimal,
    val baseIncrement: BigDecimal,
    val quoteIncrement: BigDecimal,
    val priceIncrement: BigDecimal,
    val minFunds: BigDecimal?,
)

data class Ticker(
    val symbol: String,
    val last: BigDecimal?,
    val changeRate: BigDecimal?,
    val high: BigDecimal?,
    val low: BigDecimal?,
    val volValue: BigDecimal?,
)

data class Balance(
    val currency: String,
    val balance: BigDecimal,
    val available: BigDecimal,
    val holds: BigDecimal,
)

data class Candle(val time: Long, val close: Double)

data class OpenOrder(
    val id: String,
    val symbol: String,
    val side: String,
    val type: String,
    val price: BigDecimal?,
    val size: BigDecimal?,
    val dealSize: BigDecimal?,
    val createdAt: Long,
)

data class Fill(
    val side: String,
    val price: BigDecimal?,
    val size: BigDecimal?,
    val funds: BigDecimal?,
    val fee: BigDecimal?,
    val feeCurrency: String,
    val createdAt: Long,
)

/** Příkaz zkontrolovaný a zaokrouhlený podle pravidel burzy, připravený k potvrzení. */
data class PreparedOrder(
    val symbol: String,
    val side: String,      // "buy" / "sell"
    val type: String,      // "market" / "limit"
    val size: String?,     // množství základní měny (např. BTC)
    val funds: String?,    // částka v kotační měně (jen tržní nákup)
    val price: String?,    // jen limitní příkaz
    val summary: String,
    val warning: String?,
)

// ---------- Pomocné funkce pro čísla a formátování ----------

fun String.toDec(): BigDecimal? =
    trim().replace(" ", "").replace(',', '.').toBigDecimalOrNull()

fun JSONObject.dec(name: String): BigDecimal? =
    if (isNull(name)) null else optString(name).toDec()

/** Zaokrouhlí dolů na násobek kroku (např. 0.00001 BTC). */
fun BigDecimal.roundDown(step: BigDecimal): BigDecimal =
    if (step.signum() <= 0) this else divide(step, 0, RoundingMode.DOWN).multiply(step)

fun BigDecimal.plain(): String = stripTrailingZeros().toPlainString()

fun fmt(d: BigDecimal?): String {
    if (d == null) return "–"
    val abs = d.abs()
    val scale = when {
        abs >= BigDecimal(1000) -> 2
        abs >= BigDecimal.ONE -> 4
        abs >= BigDecimal("0.01") -> 6
        else -> 8
    }
    return d.setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}

fun fmtPct(rate: BigDecimal?): String {
    if (rate == null) return "–"
    val pct = rate.multiply(BigDecimal(100)).setScale(2, RoundingMode.HALF_UP)
    return (if (pct.signum() >= 0) "+" else "") + pct.toPlainString() + " %"
}

fun fmtTime(ms: Long): String =
    if (ms <= 0) "" else SimpleDateFormat("d. M. HH:mm", Locale.getDefault()).format(Date(ms))
