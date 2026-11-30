package cz.kryptoobchod

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** Jednoduchý čárový graf zavíracích cen. */
@Composable
fun PriceChart(candles: List<Candle>, modifier: Modifier = Modifier) {
    Box(modifier) {
        if (candles.size < 2) {
            Text("Načítám graf…", Modifier.align(Alignment.Center), color = Color.Gray)
        } else {
            val up = candles.last().close >= candles.first().close
            val lineColor = if (up) BuyGreen else SellRed
            val min = candles.minOf { it.close }
            val max = candles.maxOf { it.close }
            val range = if (max - min > 0) max - min else 1.0
            Canvas(Modifier.fillMaxSize()) {
                val path = Path()
                val n = candles.size - 1
                candles.forEachIndexed { i, c ->
                    val x = size.width * i / n
                    val y = size.height - (((c.close - min) / range) * size.height).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = lineColor, style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}
