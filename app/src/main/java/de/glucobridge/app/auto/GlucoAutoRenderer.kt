package de.glucobridge.app.auto

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import de.glucobridge.app.ui.formatGlucose
import de.glucobridge.app.ui.unitLabel
import de.glucobridge.core.model.GlucoseReading
import de.glucobridge.core.model.GlucoseUnit
import de.glucobridge.core.model.Trend
import de.glucobridge.core.model.Zone
import de.glucobridge.domain.GlucoseState
import de.glucobridge.domain.PollPolicy
import de.glucobridge.domain.Settings
import kotlin.math.abs

/**
 * Gemeinsame Aufbereitung und Grafik-Darstellung fuer Android Auto (CarAppService + optionale Media-Kachel).
 */
internal object GlucoAutoRenderer {

    data class DisplaySnapshot(
        val headline: String,
        val subtitle: String,
        val zoneColorInt: Int,
        val stale: Boolean,
        val reading: GlucoseReading?,
        val history: List<GlucoseReading>,
        val settings: Settings
    )

    fun snapshot(state: GlucoseState, settings: Settings, now: Long = System.currentTimeMillis()): DisplaySnapshot {
        val (reading, history, statusNote) = when (state) {
            is GlucoseState.Content -> Triple(state.reading, state.history, null)
            is GlucoseState.Error -> {
                val last = state.last
                Triple(last?.reading, last?.history.orEmpty(), state.message)
            }
            GlucoseState.Loading -> Triple(null, emptyList(), "Lade aktuellen Wert …")
            GlucoseState.LoggedOut -> Triple(null, emptyList(), "Nicht angemeldet")
        }
        if (reading == null) {
            return DisplaySnapshot(
                headline = "GlucoBridge",
                subtitle = statusNote ?: "Noch kein Messwert",
                zoneColorInt = 0xFF64B5F6.toInt(),
                stale = true,
                reading = null,
                history = emptyList(),
                settings = settings
            )
        }
        val stale = now - reading.timestampEpochMillis > PollPolicy.staleThresholdMs(settings)
        val valStr = formatGlucose(reading.valueMgDl, settings.unit)
        val arrow = trendGlyph(reading.trend)
        val unitStr = unitLabel(settings.unit)
        val headline = if (stale) "$valStr $unitStr (veraltet)" else "$valStr $arrow $unitStr".trim()

        val prev = history.lastOrNull {
            reading.timestampEpochMillis - it.timestampEpochMillis in 3L * 60_000L..20L * 60_000L
        }
        val deltaTxt = prev?.let {
            val d = reading.valueMgDl - it.valueMgDl
            val sign = if (d > 0) "+" else if (d < 0) "−" else "±"
            val mag = if (settings.unit == GlucoseUnit.MG_DL) abs(d).toString()
            else String.format(java.util.Locale.GERMANY, "%.1f", abs(d) / 18.0182)
            "$sign$mag"
        }
        val ageMin = ((now - reading.timestampEpochMillis) / 60_000L).coerceAtLeast(0L)
        val ageTxt = if (ageMin < 1L) "gerade eben" else "vor $ageMin min"
        val zone = settings.target.zoneFor(reading.valueMgDl)
        val col = when {
            stale -> 0xFF9E9E9E.toInt()
            zone == Zone.LOW -> 0xFFEF5350.toInt()
            zone == Zone.HIGH -> 0xFFFFCA28.toInt()
            else -> 0xFF66BB6A.toInt()
        }
        val subtitle = listOfNotNull(deltaTxt, ageTxt, statusNote).joinToString(" · ")
        return DisplaySnapshot(headline, subtitle, col, stale, reading, history, settings)
    }

    /** Erzeugt eine kontrastreiche 512x512-Grafik mit Wert, Trendpfeil und 3-Stunden-Kurve fuer Auto-Displays. */
    fun renderCardBitmap(snap: DisplaySnapshot): Bitmap {
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF121619.toInt())

        val r = snap.reading
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (r == null) {
            paint.color = Color.WHITE
            paint.textSize = 42f
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            canvas.drawText(snap.headline, size / 2f, size / 2f - 10f, paint)
            paint.textSize = 26f
            paint.color = 0xFFB0BEC5.toInt()
            paint.typeface = Typeface.DEFAULT
            canvas.drawText(snap.subtitle.take(32), size / 2f, size / 2f + 36f, paint)
            return bmp
        }

        // Zielbereich-Randakzent oben
        paint.color = snap.zoneColorInt
        canvas.drawRect(0f, 0f, size.toFloat(), 12f, paint)

        // Grosse Zahl + Trend
        val valTxt = formatGlucose(r.valueMgDl, snap.settings.unit)
        val arrowTxt = if (snap.stale) "" else " ${trendGlyph(r.trend)}"
        paint.color = snap.zoneColorInt
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 136f
        val mainLine = "$valTxt$arrowTxt"
        val tw = paint.measureText(mainLine)
        if (tw > size - 48f) paint.textSize = 136f * ((size - 48f) / tw)
        canvas.drawText(mainLine, size / 2f, 168f, paint)

        // Untertitel (Einheit + Delta + Alter)
        paint.color = 0xFFCFD8DC.toInt()
        paint.typeface = Typeface.DEFAULT
        paint.textSize = 28f
        canvas.drawText("${unitLabel(snap.settings.unit)} · ${snap.subtitle}".take(38), size / 2f, 224f, paint)

        // 3h Sparkline im unteren Drittel
        val chartRect = RectF(36f, 260f, size - 36f, size - 32f)
        drawSparkline3h(canvas, chartRect, snap, paint, strokeWidth = 7f, endpointRadius = 11f)
        return bmp
    }

    /** Kompakte 3h-Sparkline mit transparentem Hintergrund fuer das Startbildschirm-/Car-Widget. */
    fun renderWidgetSparklineBitmap(
        snap: DisplaySnapshot,
        widthPx: Int = 480,
        heightPx: Int = 150
    ): Bitmap? {
        val r = snap.reading ?: return null
        val from = r.timestampEpochMillis - 3L * 3_600_000L
        val pts = snap.history.filter { it.timestampEpochMillis in from..r.timestampEpochMillis }
        if (pts.size < 2) return null

        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val chartRect = RectF(8f, 10f, widthPx - 10f, heightPx - 10f)
        drawSparkline3h(canvas, chartRect, snap, paint, strokeWidth = 5f, endpointRadius = 8f)
        return bmp
    }

    /** Kontrastreiches rundes Zahlen-Avatar-Icon fuer Android Auto MessagingStyle-Benachrichtigungen. */
    fun renderStatusBadgeBitmap(snap: DisplaySnapshot, sizePx: Int = 128): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = sizePx / 2f

        paint.style = Paint.Style.FILL
        paint.color = 0xFF121619.toInt()
        canvas.drawCircle(radius, radius, radius - 2f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = sizePx * 0.07f
        paint.color = snap.zoneColorInt
        canvas.drawCircle(radius, radius, radius - paint.strokeWidth / 2f - 2f, paint)

        val numberText = snap.reading?.let { formatGlucose(it.valueMgDl, snap.settings.unit) } ?: "--"
        paint.style = Paint.Style.FILL
        paint.color = snap.zoneColorInt
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = sizePx * 0.44f
        val maxTextWidth = sizePx * 0.74f
        val measured = paint.measureText(numberText)
        if (measured > maxTextWidth && measured > 0f) {
            paint.textSize = paint.textSize * (maxTextWidth / measured)
        }
        val fm = paint.fontMetrics
        val baseline = radius - (fm.ascent + fm.descent) / 2f
        canvas.drawText(numberText, radius, baseline, paint)
        return bmp
    }

    private fun drawSparkline3h(
        canvas: Canvas,
        chartRect: RectF,
        snap: DisplaySnapshot,
        paint: Paint,
        strokeWidth: Float,
        endpointRadius: Float
    ) {
        val r = snap.reading ?: return
        val now = r.timestampEpochMillis
        val from = now - 3L * 3_600_000L
        val pts = snap.history.filter { it.timestampEpochMillis in from..now }.sortedBy { it.timestampEpochMillis }
        if (pts.size < 2) return

        val minV = minOf(pts.minOf { it.valueMgDl }, snap.settings.target.lowMgDl) - 10
        val maxV = maxOf(pts.maxOf { it.valueMgDl }, snap.settings.target.highMgDl) + 10
        val span = (maxV - minV).coerceAtLeast(30).toFloat()
        fun xOf(ts: Long): Float = chartRect.left + chartRect.width() * (ts - from).toFloat() / (3L * 3_600_000L).toFloat()
        fun yOf(mg: Int): Float = chartRect.bottom - chartRect.height() * (mg - minV) / span

        // Zielband
        paint.style = Paint.Style.FILL
        paint.color = 0x2A66BB6A
        val yHi = yOf(snap.settings.target.highMgDl).coerceIn(chartRect.top, chartRect.bottom)
        val yLo = yOf(snap.settings.target.lowMgDl).coerceIn(chartRect.top, chartRect.bottom)
        canvas.drawRect(chartRect.left, yHi, chartRect.right, yLo, paint)

        val path = Path()
        pts.forEachIndexed { idx, p ->
            val px = xOf(p.timestampEpochMillis)
            val py = yOf(p.valueMgDl).coerceIn(chartRect.top, chartRect.bottom)
            if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        val area = Path(path).apply {
            lineTo(xOf(pts.last().timestampEpochMillis), chartRect.bottom)
            lineTo(xOf(pts.first().timestampEpochMillis), chartRect.bottom)
            close()
        }
        paint.shader = LinearGradient(
            0f, chartRect.top, 0f, chartRect.bottom,
            (snap.zoneColorInt and 0x00FFFFFF) or 0x55000000,
            0x00000000,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(area, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = strokeWidth
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = snap.zoneColorInt
        canvas.drawPath(path, paint)

        // Aktueller Endpunkt
        paint.style = Paint.Style.FILL
        canvas.drawCircle(
            xOf(r.timestampEpochMillis),
            yOf(r.valueMgDl).coerceIn(chartRect.top, chartRect.bottom),
            endpointRadius,
            paint
        )
    }

    fun applyMediaWidgetEnabled(context: Context, enabled: Boolean) {
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, GlucoMediaBrowserService::class.java),
                state,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    fun isMediaWidgetEnabled(context: Context): Boolean = runCatching {
        context.packageManager.getComponentEnabledSetting(ComponentName(context, GlucoMediaBrowserService::class.java)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    internal fun trendGlyph(t: Trend): String = when (t) {
        Trend.RISING_QUICK -> "↑"
        Trend.RISING -> "↗"
        Trend.STABLE -> "→"
        Trend.FALLING -> "↘"
        Trend.FALLING_QUICK -> "↓"
        Trend.UNKNOWN -> ""
    }
}
