package de.glucobridge.domain

import kotlin.math.exp

/*
 * TAGEBUCH (reine Logik, ohne Android): Lebensmittel, Mahlzeiten, Vorlagen, Insulin, Bewegung und die
 * Therapie-Einstellungen des Nutzers. Getrennt vom Glukose-Teil: eigene Modelle, eigener Speicher.
 *
 * Alle Therapie-Groessen (Faktoren, Zielwert, Wirkdauer) traegt der Nutzer selbst ein. Die Berechnung
 * eines Insulin-Vorschlags liegt NICHT hier, sondern hinter [DoseSuggester] in einem privaten Modul.
 */

enum class DayPart(val label: String) { MORNING("morgens"), NOON("mittags"), EVENING("abends") }

enum class FoodSource { OWN, BARCODE, BLS, SWISS, USDA, PHOTO, IMPORT }

fun FoodSource.label(): String = when (this) {
    FoodSource.OWN -> "Eigenes"
    FoodSource.BARCODE -> "Open Food Facts"
    FoodSource.BLS -> "BLS"
    FoodSource.SWISS -> "Schweizer DB"
    FoodSource.USDA -> "USDA"
    FoodSource.PHOTO -> "Foto"
    FoodSource.IMPORT -> "Import"
}

/** Marke an einem Lebensmittel oder Gericht: wozu es passt. Mehrere moeglich; die ersten drei haengen an der Uhrzeit. */
enum class MealTag(val label: String) {
    MORNING("Morgens"), NOON("Mittags"), EVENING("Abends"), SNACK("Snacks"), DRINK("Getränke");

    companion object {
        fun parse(text: String): Set<MealTag> =
            text.split(',').mapNotNull { name -> entries.firstOrNull { it.name == name.trim() } }.toSet()
        fun text(tags: Set<MealTag>): String = entries.filter { it in tags }.joinToString(",") { it.name }
    }
}

/** Wie der Umrechnungsfaktor roh -> gegart ermittelt wurde. */
enum class CookFactorSource(val label: String) {
    USER("selbst gewogen"),
    PACKAGING("Packung"),
    REFERENCE("Referenz"),
    ESTIMATED("geschätzt")
}

/** Ein Lebensmittel der eigenen Datenbank. Naehrwerte je 100 g (Basis i. d. R. Packung/roh); [portionGrams] = uebliche Portion (0 = keine). */
data class Food(
    val id: String,
    val name: String,
    val carbsPer100g: Double,
    val portionName: String = "",
    val portionGrams: Double = 0.0,
    val favorite: Boolean = false,
    val source: FoodSource = FoodSource.OWN,
    val barcode: String = "",
    val uses: Int = 0,
    val lastUsed: Long = 0L,
    val fatPer100g: Double? = null,
    val proteinPer100g: Double? = null,
    val kcalPer100g: Double? = null,
    val tags: Set<MealTag> = emptySet(),
    /** Zeitpunkt der letzten Online-Pruefung/Uebernahme (ms); 0 = noch nicht online geprueft. */
    val verifiedAt: Long = 0L,
    val sugarPer100g: Double? = null,
    val fiberPer100g: Double? = null,
    /** Gar-/Quellfaktor (Gewicht gegart / Gewicht roh, z. B. 2,4 fuer Nudeln). */
    val cookFactor: Double? = null,
    /** Zuletzt gewogenes Rohgewicht (g) als Referenz fuer den Nutzer. */
    val cookRawGrams: Double? = null,
    /** Zuletzt gewogenes gekochtes/zubereitetes Gewicht (g) als Referenz. */
    val cookPreparedGrams: Double? = null,
    /** Expliziter KH-Wert je 100 g im zubereiteten Zustand (z. B. Open Food Facts prepared), falls abweichend von Reinwasser-Skalierung. */
    val preparedCarbsPer100g: Double? = null,
    val cookFactorSource: CookFactorSource? = null,
    /** Ob beim Auswaehlen dieses Lebensmittels direkt "gekocht" aktiv sein soll. */
    val defaultCooked: Boolean = false,
    /** Zwischengespeichertes Rohgewicht (g), bis nach dem Kochen das Endgewicht gewogen wird. */
    val pendingRawGrams: Double? = null,
    /** Optionales Foto des Produkts (Dateiname in files/journal/photos). */
    val photo: String = "",
    /** Weitere verknuepfte Strichcodes (z. B. andere Packungsgroesse desselben Produkts). */
    val extraBarcodes: List<String> = emptyList()
) {
    /** KH je 100 g im gekochten/zubereiteten Zustand, falls Umrechnung oder Herstellerwert vorliegt. */
    fun cookedCarbsPer100g(): Double? {
        preparedCarbsPer100g?.takeIf { it.isFinite() && it in 0.0..100.0 }?.let { return it }
        val cf = cookFactor?.takeIf { it.isFinite() && it in 0.2..8.0 } ?: return null
        return (carbsPer100g / cf).coerceIn(0.0, 100.0)
    }

    fun hasCookConversion(): Boolean = cookedCarbsPer100g() != null

    fun effectiveCarbsPer100g(cooked: Boolean): Double =
        if (cooked) cookedCarbsPer100g() ?: carbsPer100g else carbsPer100g

    fun allBarcodes(): List<String> =
        (listOf(barcode) + extraBarcodes)
            .map { it.filter(Char::isDigit) }
            .filter { it.isNotEmpty() }
            .distinct()

    fun matchesBarcode(code: String): Boolean =
        allBarcodes().any { FoodDedupe.sameBarcode(it, code) }

    fun withAddedBarcode(code: String): Food {
        val digits = code.filter(Char::isDigit)
        if (digits.isEmpty() || matchesBarcode(digits)) return this
        return if (barcode.isBlank()) copy(barcode = digits)
        else copy(extraBarcodes = extraBarcodes + digits)
    }

    fun withoutBarcode(code: String): Food {
        val primaryMatches = barcode.isNotBlank() && FoodDedupe.sameBarcode(barcode, code)
        val remainingExtra = extraBarcodes.filterNot { FoodDedupe.sameBarcode(it, code) }
        return if (primaryMatches) {
            val nextPrimary = remainingExtra.firstOrNull().orEmpty()
            val rest = if (nextPrimary.isEmpty()) emptyList() else remainingExtra.drop(1)
            copy(barcode = nextPrimary, extraBarcodes = rest)
        } else {
            copy(extraBarcodes = remainingExtra)
        }
    }
}

/** Eine Position einer Mahlzeit. Werte sind kopiert - spaeteres Aendern des Lebensmittels aendert alte Eintraege nicht. */
data class MealItem(
    val name: String,
    val grams: Double,
    val carbsPer100g: Double,
    val foodId: String = "",
    val cooked: Boolean = false
) {
    val carbs: Double get() = grams * carbsPer100g / 100.0
    /** Schnelleintrag "nur KH": Gramm = KH. */
    val isPlainCarbs: Boolean get() = foodId.isEmpty() && carbsPer100g == 100.0 && name == PLAIN_CARBS
    /** Benannte Position, von der nur die KH bekannt sind (z. B. aus einem Import): Gramm = KH, kein Gewicht. */
    val isNamedCarbs: Boolean get() = foodId == CARBS_ONLY
    /** Es gibt kein Gewicht, nur die KH-Menge. */
    val carbsOnly: Boolean get() = isPlainCarbs || isNamedCarbs
    /** KH je 100 g sind nur geschaetzt (Foto-Erkennung ohne Treffer in einer Datenbank) - der Nutzer soll pruefen. */
    val isEstimated: Boolean get() = foodId == ESTIMATED
    /** Portion aus einem fertigen Topf-Rezept (Gewicht = fertiges Tellergewicht, KH/100g = fertig). */
    val isPotPortion: Boolean get() = foodId == POT_UNSAVED || foodId.startsWith(POT_PREFIX)
    /** ID des zugrundeliegenden Topf-Rezepts, falls gespeichert. */
    val potTemplateId: String?
        get() = if (foodId.startsWith(POT_PREFIX)) foodId.removePrefix(POT_PREFIX).takeIf { it.isNotEmpty() } else null

    companion object {
        const val PLAIN_CARBS = "KH"
        /** Kennung statt eines Lebensmittels: Position mit Namen, aber ohne Gewicht (siehe [isNamedCarbs]). */
        const val CARBS_ONLY = "~kh"
        /** Kennung statt eines Lebensmittels: KH je 100 g geschaetzt, nicht aus einer Datenbank (siehe [isEstimated]). */
        const val ESTIMATED = "~ki"
        /** Kennung fuer eine Portion aus einem gespeicherten Topf-Rezept (`~pot:<templateId>`). */
        const val POT_PREFIX = "~pot:"
        /** Kennung fuer eine einmalig abgenommene Topf-Portion ohne gespeichertes Rezept. */
        const val POT_UNSAVED = "~pot"
        fun potRef(templateId: String): String = "$POT_PREFIX$templateId"
        fun plainCarbs(carbs: Double) = MealItem(PLAIN_CARBS, carbs, 100.0)
        fun namedCarbs(name: String, carbs: Double) = MealItem(name, carbs, 100.0, CARBS_ONLY)
    }
}

data class Meal(
    val id: String,
    val time: Long,
    val items: List<MealItem>,
    val name: String = "",
    val templateId: String = "",
    val note: String = "",
    val photo: String = "",
    /** Fett, Eiweiss, Brennwert, Zucker und Ballaststoffe der ganzen Mahlzeit, falls bekannt. */
    val fat: Double? = null,
    val protein: Double? = null,
    val kcal: Double? = null,
    val sugar: Double? = null,
    val fiber: Double? = null
) {
    val carbs: Double get() = items.sumOf { it.carbs }
    /** Fett-Protein-Einheiten (FPE): (Fett * 9 + Eiweiss * 4) / 100 kcal. null, wenn weder Fett noch Eiweiss bekannt ist. */
    val fpe: Double?
        get() = if (fat != null || protein != null) ((fat ?: 0.0) * 9.0 + (protein ?: 0.0) * 4.0) / 100.0 else null
}

/** Gespeicherte Mahlzeit ("Fruehstueck") oder Topf-Rezept ("Bolognese") zum Wiederverwenden. */
data class MealTemplate(
    val id: String,
    val name: String,
    val items: List<MealItem>,
    val uses: Int = 0,
    val lastUsed: Long = 0L,
    val tags: Set<MealTag> = emptySet(),
    /** Auf dem Start unter den Favoriten zeigen. */
    val favorite: Boolean = true,
    /** Fertiges Gesamtgewicht des ganzen Topfes / Blechs (g); null = normales Gericht. */
    val yieldGrams: Double? = null,
    /** Uebliche Tellerportion (g) fuer Topf-Rezepte. */
    val defaultPortionGrams: Double? = null,
    /** Gemerktes Leergewicht des Topfes / der Form (Tara in g). */
    val potTareGrams: Double? = null,
    /** Optionaler Strichcode fuer das gespeicherte Gericht / Fertiggericht. */
    val barcode: String = "",
    /** Optionales Foto des Gerichts (Dateiname in files/journal/photos). */
    val photo: String = "",
    /** Optional vom Nutzer hinterlegter Standard-SEA in Minuten (null = keiner). */
    val defaultSeaMin: Int? = null,
    /** Optionaler Standard-Split als kompakte Spezifikation (z. B. "60:0,40:120"). */
    val defaultSplitSpec: String = ""
) {
    val carbs: Double get() = items.sumOf { it.carbs }
    val isPotRecipe: Boolean get() = (yieldGrams ?: 0.0).let { it.isFinite() && it > 0.0 }
    val carbsPer100gYield: Double?
        get() = yieldGrams?.takeIf { it.isFinite() && it > 0.0 }?.let { (carbs / it * 100.0).coerceIn(0.0, 100.0) }
    val displayCarbs: Double
        get() {
            val y = yieldGrams?.takeIf { it.isFinite() && it > 0.0 } ?: return carbs
            val p = defaultPortionGrams?.takeIf { it.isFinite() && it > 0.0 } ?: return carbs
            return carbs * (p / y)
        }

    fun matchesBarcode(code: String): Boolean =
        barcode.split(',').any { it.isNotBlank() && FoodDedupe.sameBarcode(it, code) }
}

enum class InsulinKind { BOLUS, BASAL }

/** [units] = tatsaechlich gespritzt; [calculated] = was die Rechnung ergab (null = ohne Rechnung eingetragen). */
data class InsulinDose(
    val id: String,
    val time: Long,
    val units: Double,
    val kind: InsulinKind,
    val mealId: String = "",
    val calculated: Double? = null,
    val note: String = ""
)

/**
 * Bewegung, in der Regel von der Uhr gemeldet (siehe ActivityTracker). [end] = 0: laeuft noch.
 * [samples]/[hrAt]: Zahl und Zeit der Pulsmessungen im Mittel; [lastAt]: letzte Meldung zu diesem Eintrag.
 */
data class ActivityEvent(
    val id: String,
    val start: Long,
    val end: Long,
    val type: String,
    val avgHr: Int = 0,
    val maxHr: Int = 0,
    val samples: Int = 0,
    val hrAt: Long = 0L,
    val lastAt: Long = 0L
) {
    val ongoing: Boolean get() = end == 0L
}

/** Geplante taegliche Basisinsulin-Gabe (Name, Uhrzeit in Minuten ab 00:00, Soll-IE, Erinnerung ein/aus). */
data class BasalSlot(
    val id: String,
    val label: String,
    val minuteOfDay: Int,
    val units: Double,
    val reminderEnabled: Boolean = true
)

/**
 * Therapie-Einstellungen des Nutzers. Listen haben je einen Wert fuer morgens / mittags / abends
 * (null = nicht eingetragen). Mahlzeiten-Faktor in IE je 10 g KH, Korrekturfaktor in mg/dL je IE.
 */
data class TherapySettings(
    val noonStartMin: Int = 11 * 60,
    val eveningStartMin: Int = 17 * 60,
    val morningStartMin: Int = 5 * 60,
    val carbFactor: List<Double?> = listOf(null, null, null),
    val correctionFactor: List<Double?> = listOf(null, null, null),
    val targetMgDl: List<Int?> = listOf(null, null, null),
    /** Rechnung anzeigen (nur wirksam, wenn das private Dosis-Modul vorhanden ist). */
    val suggestionEnabled: Boolean = false,
    val correctionEnabled: Boolean = false,
    /** Schritt des Pens - nur fuer die beiden Nachbarwerte neben dem Ergebnis; gerundet wird nicht. */
    val penStep: Double = 1.0,
    val maxDose: Double? = null,
    val bolusName: String = "Fiasp",
    val bolusPeakMin: Int = 55,
    val bolusDurationMin: Int = 360,
    val basalName: String = "Toujeo",
    val basalMorning: Double? = null,
    val basalEvening: Double? = null,
    /** Optionale Wirkdauer des Basalinsulins in Stunden (null = Standard aus dem Insulinnamen). */
    val basalDurationHours: Int? = null,
    /** Mahlzeiten und Insulin als Marken im Glukose-Diagramm zeigen. */
    val showInChart: Boolean = true,
    /** USDA FoodData Central bei der Online-Suche mit abfragen. */
    val usdaEnabled: Boolean = true,
    /** Mindestzahl ruhiger Faelle fuer eine Erfahrungskurve / Auswertung (1..20). */
    val minQuietCases: Int = 3,
    /** Flexibler Basal-Plan (Uhrzeiten & Mengen). Leer = aus [basalMorning]/[basalEvening] ableiten. */
    val basalSchedule: List<BasalSlot> = emptyList()
) {
    /** Tageszeit zu einer Minute des Tages (0..1439). Abends reicht ueber Mitternacht bis zum Morgen. */
    fun dayPart(minuteOfDay: Int): DayPart = when {
        minuteOfDay in morningStartMin until noonStartMin -> DayPart.MORNING
        minuteOfDay in noonStartMin until eveningStartMin -> DayPart.NOON
        else -> DayPart.EVENING
    }

    fun carbFactorAt(minuteOfDay: Int): Double? = carbFactor.getOrNull(dayPart(minuteOfDay).ordinal)
    fun correctionFactorAt(minuteOfDay: Int): Double? = correctionFactor.getOrNull(dayPart(minuteOfDay).ordinal)
    fun targetAt(minuteOfDay: Int): Int? = targetMgDl.getOrNull(dayPart(minuteOfDay).ordinal)
    fun bolusCurve(): InsulinCurve = InsulinCurve(bolusPeakMin.toDouble(), bolusDurationMin.toDouble())
    fun effectiveBasalDurationHours(): Int = (basalDurationHours ?: defaultBasalDurationHours(basalName)).coerceIn(8, 72)
    fun basalCurve(): BasalCurve = BasalCurve(effectiveBasalDurationHours().toDouble())

    fun effectiveBasalSchedule(): List<BasalSlot> {
        if (basalSchedule.isNotEmpty()) return basalSchedule.sortedBy { it.minuteOfDay }
        return buildList {
            basalMorning?.takeIf { it > 0.0 }?.let { u ->
                add(BasalSlot("legacy_morning", "Morgens", 7 * 60, u, reminderEnabled = false))
            }
            basalEvening?.takeIf { it > 0.0 }?.let { u ->
                add(BasalSlot("legacy_evening", "Abends", 22 * 60, u, reminderEnabled = false))
            }
        }
    }

    fun totalBasalDaily(): Double = effectiveBasalSchedule().sumOf { it.units }
}

/** Typische Wirkdauer (h) anhand des Basal-Namens (z. B. Toujeo 36 h, Tresiba 42 h, Levemir 18 h, sonst 24 h). */
fun defaultBasalDurationHours(name: String): Int {
    val n = name.lowercase()
    return when {
        "tresiba" in n || "degludec" in n -> 42
        "toujeo" in n || "u300" in n -> 36
        "levemir" in n || "detemir" in n -> 18
        "nph" in n || "protaphane" in n || "huminsulin" in n -> 14
        else -> 24
    }
}

/**
 * Pharmakokinetisches Trapez-Modell fuer Basalinsulin ueber [durationHours] (z. B. Toujeo 36 h, Tresiba 42 h):
 * sanfter Anlauf [0, t1] (ca. 16 % / bis max. 6 h), breites Plateau [t1, t2] (bis 60 % der Wirkdauer),
 * langsamer Auslauf [t2, D].
 *  - [ratePerHour]: momentane Freisetzungsrate in Bruchteil der Dosis pro Stunde (Integral = 1,0).
 *  - [remaining]: exakt dazu passender noch im Depot verbleibender Anteil (1,0 bei t <= 0, 0,0 bei t >= D).
 */
class BasalCurve(durationHours: Double) {
    private val d = (durationHours * 60.0).coerceAtLeast(240.0)
    private val t1 = (d * 0.16).coerceIn(90.0, 360.0)
    private val t2 = (d * 0.60).coerceAtLeast(t1 + 60.0).coerceAtMost(d - 60.0)
    private val totalArea = 0.5 * t1 + (t2 - t1) + 0.5 * (d - t2)

    /** Anteil der Dosis, der zum Zeitpunkt [tMin] pro Stunde freigesetzt wird (Einheit: 1/h). */
    fun ratePerHour(tMin: Double): Double = when {
        tMin <= 0.0 || tMin >= d -> 0.0
        tMin < t1 -> (tMin / t1) * (60.0 / totalArea)
        tMin <= t2 -> 60.0 / totalArea
        else -> ((d - tMin) / (d - t2)) * (60.0 / totalArea)
    }

    fun remaining(tMin: Double): Double = when {
        tMin <= 0.0 -> 1.0
        tMin >= d -> 0.0
        tMin <= t1 -> (1.0 - (0.5 * tMin * tMin / t1) / totalArea).coerceIn(0.0, 1.0)
        tMin <= t2 -> (1.0 - (0.5 * t1 + (tMin - t1)) / totalArea).coerceIn(0.0, 1.0)
        else -> {
            val rem = d - tMin
            val rampLen = d - t2
            (0.5 * rem * rem / rampLen / totalArea).coerceIn(0.0, 1.0)
        }
    }

    /** Aktuelle geschaetzte Basal-Wirkrate in IE/Stunde zum Zeitpunkt [now] ueber alle sich ueberlagernden Gaben. */
    fun activityPerHour(doses: List<InsulinDose>, now: Long): Double {
        val windowMs = (d * 60_000.0).toLong()
        var sum = 0.0
        for (dose in doses) {
            if (dose.kind != InsulinKind.BASAL || dose.units <= 0.0 || dose.time > now) continue
            val elapsedMs = now - dose.time
            if (elapsedMs < windowMs) {
                sum += dose.units * ratePerHour(elapsedMs / 60_000.0)
            }
        }
        return sum
    }

    /** Noch aktives/verbleibendes Basalinsulin (IE) zum Zeitpunkt [now] aus den eingetragenen Gaben. */
    fun active(doses: List<InsulinDose>, now: Long): Double {
        val windowMs = (d * 60_000.0).toLong()
        var sum = 0.0
        for (dose in doses) {
            if (dose.kind != InsulinKind.BASAL || dose.units <= 0.0 || dose.time > now) continue
            val elapsedMs = now - dose.time
            if (elapsedMs < windowMs) {
                sum += dose.units * remaining(elapsedMs / 60_000.0)
            }
        }
        return sum
    }
}

/**
 * Wirkkurve eines Bolusinsulins: Exponentialmodell, wie es Loop verwendet (Wirkgipfel [peakMin],
 * Wirkdauer [durationMin]). [remaining] = Anteil der Dosis, der nach t Minuten noch nicht gewirkt hat;
 * [activity] = Anteil, der pro Minute wirkt.
 */
class InsulinCurve(peakMin: Double, durationMin: Double) {
    private val td = durationMin.coerceAtLeast(120.0)
    private val tp = peakMin.coerceIn(20.0, td / 2.0 - 1.0)
    private val tau = tp * (1 - tp / td) / (1 - 2 * tp / td)
    private val a = 2 * tau / td
    private val s = 1 / (1 - a + (1 + a) * exp(-td / tau))

    fun remaining(tMin: Double): Double = when {
        tMin <= 0.0 -> 1.0
        tMin >= td -> 0.0
        else -> 1 - s * (1 - a) * ((tMin * tMin / (tau * td * (1 - a)) - tMin / tau - 1) * exp(-tMin / tau) + 1)
    }

    fun activity(tMin: Double): Double =
        if (tMin <= 0.0 || tMin >= td) 0.0 else (s / (tau * tau)) * tMin * (1 - tMin / td) * exp(-tMin / tau)

    /** Noch aktives Bolusinsulin (IE) zum Zeitpunkt [now] aus den eingetragenen Gaben. */
    fun active(doses: List<InsulinDose>, now: Long): Double {
        var sum = 0.0
        for (d in doses) {
            if (d.kind != InsulinKind.BOLUS || d.time > now) continue
            sum += d.units * remaining((now - d.time) / 60_000.0)
        }
        return sum
    }
}

/** Was die Dosis-Rechnung braucht. [glucoseUsable] = frischer, unauffaelliger Messwert (sonst keine Korrektur). */
data class DoseInput(
    val carbs: Double?,
    val time: Long,
    val minuteOfDay: Int,
    val glucose: Int?,
    val glucoseUsable: Boolean,
    val glucoseIssue: String = "",
    val falling: Boolean = false,
    val doses: List<InsulinDose> = emptyList()
)

/** Eine Zeile der sichtbaren Rechnung. */
data class DoseLine(val label: String, val detail: String, val units: Double?)

/** [total] ist das ungerundete Ergebnis - gerundet wird nicht, das entscheidet der Nutzer. */
data class DoseSuggestion(val lines: List<DoseLine>, val total: Double?, val notes: List<String>)

/**
 * Schnittstelle zur Dosis-Rechnung. Die Umsetzung liegt in einem privaten, nicht veroeffentlichten Modul;
 * fehlt es, gibt es in der App kein Vorschlagsfeld.
 */
interface DoseSuggester {
    fun suggest(input: DoseInput, settings: TherapySettings): DoseSuggestion
}

/** Kontext-/Ausnahmetyp fuer Notizen und separate Auswertungen (Alkohol, Krankheit, Stress, Sensor, Ausnahme). */
enum class ContextTag(val label: String, val effectWindowMs: Long) {
    ALCOHOL("Alkohol", 12L * 60 * 60_000L),
    ILLNESS("Krankheit", 24L * 60 * 60_000L),
    STRESS("Stress", 6L * 60 * 60_000L),
    NEW_SENSOR("Neuer Sensor", 24L * 60 * 60_000L),
    OTHER("Ausnahme", 6L * 60 * 60_000L);

    companion object {
        fun parseOrNull(text: String): ContextTag? =
            entries.firstOrNull { it.name.equals(text.trim(), ignoreCase = true) }
    }
}

/** Freie Notiz mit Zeit und optionaler Kontext-Marke (z. B. "blutig gemessen 92", Krankheit, Alkohol). */
data class JournalNote(val id: String, val time: Long, val text: String, val tag: ContextTag? = null)

enum class PlannedBolusKind { SEA_EAT, SPLIT_BOLUS, BASAL }

enum class PlannedBolusStatus { PENDING, TAKEN, SKIPPED }

/** Geplanter SEA-Ess-Timer oder zukuenftiger Split-Bolus (kein aktives Insulin bis zur Bestaetigung). */
data class PlannedBolus(
    val id: String,
    val mealId: String = "",
    val mealTitle: String = "",
    val kind: PlannedBolusKind,
    val plannedTime: Long,
    val units: Double = 0.0,
    val partIndex: Int = 2,
    val partTotal: Int = 2,
    val createdAt: Long = 0L,
    val status: PlannedBolusStatus = PlannedBolusStatus.PENDING,
    val takenDoseId: String = "",
    val penStep: Double = 1.0
)

/** Der ganze Tagebuch-Bestand. Klein genug, um ihn im Speicher zu halten. */
data class Journal(
    val foods: List<Food> = emptyList(),
    val templates: List<MealTemplate> = emptyList(),
    val meals: List<Meal> = emptyList(),
    val doses: List<InsulinDose> = emptyList(),
    val activities: List<ActivityEvent> = emptyList(),
    val therapy: TherapySettings = TherapySettings(),
    /** Glukoseverlaeufe um die Mahlzeiten (siehe MealAnalysis). */
    val episodes: List<Episode> = emptyList(),
    val notes: List<JournalNote> = emptyList(),
    val plannedBoluses: List<PlannedBolus> = emptyList()
)

enum class JournalPart { FOODS, TEMPLATES, MEALS, DOSES, ACTIVITIES, THERAPY, EPISODES, NOTES, PLANNED }

interface JournalStore {
    suspend fun load(): Journal
    /** Speichert die genannten Teile des Bestands. */
    suspend fun save(journal: Journal, parts: Set<JournalPart>)
}

class MemoryJournalStore(private var journal: Journal = Journal()) : JournalStore {
    override suspend fun load(): Journal = journal
    override suspend fun save(journal: Journal, parts: Set<JournalPart>) { this.journal = journal }
}

/**
 * Speicherformat: eine Zeile je Datensatz, Felder durch Tabulator getrennt. Bewusst schlicht und ohne
 * Fremdbibliothek - der Bestand ist klein, und das Format laesst sich um Felder erweitern (fehlende Felder
 * am Zeilenende bekommen ihre Vorgabe). Unlesbare Zeilen werden uebersprungen.
 */
object JournalCodec {
    private const val ITEM_SEP = '\u001E'
    private const val FIELD_SEP = '\u001F'

    private fun esc(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> {}
            ITEM_SEP, FIELD_SEP -> append(' ')
            else -> append(c)
        }
    }

    private fun unesc(s: String): String {
        if (!s.contains('\\')) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    else -> out.append(s[i + 1])
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun num(d: Double?): String = d?.toString() ?: ""
    private fun line(vararg fields: Any?): String = fields.joinToString("\t") { esc(it?.toString() ?: "") }
    private fun split(line: String): List<String> = line.split('\t').map { unesc(it) }
    private fun List<String>.s(i: Int): String = getOrNull(i) ?: ""
    private fun List<String>.d(i: Int): Double? = getOrNull(i)?.toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun List<String>.l(i: Int): Long = getOrNull(i)?.toLongOrNull() ?: 0L
    private fun List<String>.n(i: Int): Int = getOrNull(i)?.toIntOrNull() ?: 0

    private fun items(list: List<MealItem>): String = list.joinToString(ITEM_SEP.toString()) {
        if (it.cooked) listOf(esc(it.name), it.grams.toString(), it.carbsPer100g.toString(), esc(it.foodId), "1").joinToString(FIELD_SEP.toString())
        else listOf(esc(it.name), it.grams.toString(), it.carbsPer100g.toString(), esc(it.foodId)).joinToString(FIELD_SEP.toString())
    }

    private fun parseItems(s: String): List<MealItem> =
        if (s.isEmpty()) emptyList() else s.split(ITEM_SEP).mapNotNull { part ->
            val f = part.split(FIELD_SEP)
            val grams = f.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
            val c100 = f.getOrNull(2)?.toDoubleOrNull() ?: return@mapNotNull null
            MealItem(unesc(f[0]), grams, c100, unesc(f.getOrNull(3) ?: ""), f.getOrNull(4) == "1")
        }

    // Die Positionen stehen als ein Feld in der Zeile; ihre Trennzeichen kommen in Namen nicht vor (esc).
    private fun itemsField(list: List<MealItem>): String = items(list)

    fun foodLine(f: Food): String = line(
        f.id, f.name, f.carbsPer100g, f.portionName, f.portionGrams, if (f.favorite) 1 else 0, f.source.name,
        f.barcode, f.uses, f.lastUsed, num(f.fatPer100g), num(f.proteinPer100g), num(f.kcalPer100g), MealTag.text(f.tags),
        f.verifiedAt, num(f.sugarPer100g), num(f.fiberPer100g),
        num(f.cookFactor), num(f.cookRawGrams), num(f.cookPreparedGrams), num(f.preparedCarbsPer100g),
        f.cookFactorSource?.name ?: "", if (f.defaultCooked) 1 else 0, num(f.pendingRawGrams),
        f.photo, f.extraBarcodes.joinToString(",")
    )

    fun parseFood(line: String): Food? {
        val f = split(line)
        if (f.s(0).isEmpty()) return null
        return Food(
            f.s(0), f.s(1), f.d(2) ?: return null, f.s(3), f.d(4) ?: 0.0, f.s(5) == "1",
            runCatching { FoodSource.valueOf(f.s(6)) }.getOrDefault(FoodSource.OWN),
            f.s(7), f.n(8), f.l(9), f.d(10), f.d(11), f.d(12), MealTag.parse(f.s(13)),
            f.l(14), f.d(15), f.d(16),
            f.d(17)?.takeIf { it in 0.2..8.0 },
            f.d(18)?.takeIf { it > 0.0 },
            f.d(19)?.takeIf { it > 0.0 },
            f.d(20)?.takeIf { it in 0.0..100.0 },
            f.s(21).takeIf { it.isNotEmpty() }?.let { srcName -> CookFactorSource.entries.firstOrNull { it.name == srcName } },
            f.s(22) == "1",
            f.d(23)?.takeIf { it > 0.0 },
            f.s(24),
            f.s(25).split(',').map { it.trim() }.filter { it.isNotEmpty() }
        )
    }

    fun mealLine(m: Meal): String =
        listOf(
            esc(m.id), m.time.toString(), itemsField(m.items), esc(m.name), esc(m.templateId), esc(m.note), esc(m.photo),
            num(m.fat), num(m.protein), num(m.kcal), num(m.sugar), num(m.fiber)
        ).joinToString("\t")

    fun parseMeal(line: String): Meal? {
        val raw = line.split('\t')
        val id = unesc(raw.getOrNull(0) ?: "")
        val time = raw.getOrNull(1)?.toLongOrNull() ?: return null
        if (id.isEmpty()) return null
        return Meal(
            id, time, parseItems(raw.getOrNull(2) ?: ""), unesc(raw.getOrNull(3) ?: ""),
            unesc(raw.getOrNull(4) ?: ""), unesc(raw.getOrNull(5) ?: ""), unesc(raw.getOrNull(6) ?: ""),
            raw.getOrNull(7)?.toDoubleOrNull(), raw.getOrNull(8)?.toDoubleOrNull(), raw.getOrNull(9)?.toDoubleOrNull(),
            raw.getOrNull(10)?.toDoubleOrNull(), raw.getOrNull(11)?.toDoubleOrNull()
        )
    }

    fun templateLine(t: MealTemplate): String =
        listOf(
            esc(t.id), esc(t.name), itemsField(t.items), t.uses.toString(), t.lastUsed.toString(), MealTag.text(t.tags),
            if (t.favorite) "1" else "0", num(t.yieldGrams), num(t.defaultPortionGrams), num(t.potTareGrams),
            esc(t.barcode), esc(t.photo), t.defaultSeaMin?.toString() ?: "", esc(t.defaultSplitSpec)
        ).joinToString("\t")

    fun parseTemplate(line: String): MealTemplate? {
        val raw = line.split('\t')
        val id = unesc(raw.getOrNull(0) ?: "")
        if (id.isEmpty()) return null
        return MealTemplate(
            id, unesc(raw.getOrNull(1) ?: ""), parseItems(raw.getOrNull(2) ?: ""),
            raw.getOrNull(3)?.toIntOrNull() ?: 0, raw.getOrNull(4)?.toLongOrNull() ?: 0L,
            MealTag.parse(raw.getOrNull(5) ?: ""), raw.getOrNull(6) != "0",
            raw.getOrNull(7)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 },
            raw.getOrNull(8)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 },
            raw.getOrNull(9)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
            unesc(raw.getOrNull(10) ?: ""),
            unesc(raw.getOrNull(11) ?: ""),
            raw.getOrNull(12)?.toIntOrNull()?.takeIf { it in -45..90 },
            unesc(raw.getOrNull(13) ?: "")
        )
    }

    fun plannedLine(p: PlannedBolus): String = line(
        p.id, p.mealId, p.mealTitle, p.kind.name, p.plannedTime,
        p.units, p.partIndex, p.partTotal, p.createdAt,
        p.status.name, p.takenDoseId, p.penStep
    )

    fun parsePlanned(line: String): PlannedBolus? {
        val f = split(line)
        if (f.s(0).isEmpty()) return null
        val kind = runCatching { PlannedBolusKind.valueOf(f.s(3)) }.getOrNull() ?: return null
        val time = f.getOrNull(4)?.toLongOrNull() ?: return null
        val status = runCatching { PlannedBolusStatus.valueOf(f.s(9)) }.getOrDefault(PlannedBolusStatus.PENDING)
        return PlannedBolus(
            id = f.s(0),
            mealId = f.s(1),
            mealTitle = f.s(2),
            kind = kind,
            plannedTime = time,
            units = f.d(5) ?: 0.0,
            partIndex = f.n(6).coerceAtLeast(1),
            partTotal = f.n(7).coerceAtLeast(1),
            createdAt = f.l(8),
            status = status,
            takenDoseId = f.s(10),
            penStep = f.d(11)?.takeIf { it > 0.0 } ?: 1.0
        )
    }

    fun doseLine(d: InsulinDose): String = line(d.id, d.time, d.units, d.kind.name, d.mealId, num(d.calculated), d.note)

    fun parseDose(line: String): InsulinDose? {
        val f = split(line)
        if (f.s(0).isEmpty()) return null
        return InsulinDose(
            f.s(0), f.getOrNull(1)?.toLongOrNull() ?: return null, f.d(2) ?: return null,
            runCatching { InsulinKind.valueOf(f.s(3)) }.getOrNull() ?: return null, f.s(4), f.d(5), f.s(6)
        )
    }

    fun activityLine(a: ActivityEvent): String =
        line(a.id, a.start, a.end, a.type, a.avgHr, a.maxHr, a.samples, a.hrAt, a.lastAt)

    fun parseActivity(line: String): ActivityEvent? {
        val f = split(line)
        if (f.s(0).isEmpty()) return null
        return ActivityEvent(
            f.s(0), f.getOrNull(1)?.toLongOrNull() ?: return null, f.l(2), f.s(3), f.n(4), f.n(5), f.n(6), f.l(7), f.l(8)
        )
    }

    fun noteLine(n: JournalNote): String = line(n.id, n.time, n.text, n.tag?.name ?: "")

    fun parseNote(line: String): JournalNote? {
        val f = split(line)
        if (f.s(0).isEmpty()) return null
        val tag = ContextTag.parseOrNull(f.s(3))
        if (f.s(2).isBlank() && tag == null) return null
        return JournalNote(f.s(0), f.getOrNull(1)?.toLongOrNull() ?: return null, f.s(2), tag)
    }

    fun episodeLine(e: Episode): String = line(e.mealId, e.mealTime, e.values.joinToString(","))

    fun parseEpisode(line: String): Episode? {
        val f = split(line)
        if (f.s(0).isEmpty()) return null
        val time = f.getOrNull(1)?.toLongOrNull() ?: return null
        val values = f.s(2).split(',').map { it.toIntOrNull() ?: return null }
        return when (values.size) {
            Episodes.SIZE -> Episode(f.s(0), time, values)
            Episodes.LEGACY_SIZE -> Episode(f.s(0), time, values + List(Episodes.SIZE - Episodes.LEGACY_SIZE) { 0 })
            else -> null
        }
    }

    private fun triple(list: List<Any?>): String = (0..2).joinToString(";") { list.getOrNull(it)?.toString() ?: "" }
    private fun doubles(s: String?): List<Double?> = (s ?: "").split(';').let { p -> (0..2).map { p.getOrNull(it)?.toDoubleOrNull() } }
    private fun ints(s: String?): List<Int?> = (s ?: "").split(';').let { p -> (0..2).map { p.getOrNull(it)?.toIntOrNull() } }

    private fun encodeBasalSchedule(list: List<BasalSlot>): String =
        list.joinToString(";") { slot ->
            val id = esc(slot.id.replace('|', ' ').replace(';', ',').ifBlank { "slot" })
            val lbl = esc(slot.label.replace('|', ' ').replace(';', ','))
            listOf(id, lbl, slot.minuteOfDay.coerceIn(0, 1439), slot.units, if (slot.reminderEnabled) 1 else 0).joinToString("|")
        }

    private fun parseBasalSchedule(raw: String?): List<BasalSlot> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(';').mapIndexedNotNull { idx, token ->
            val p = token.split('|')
            if (p.size < 4) return@mapIndexedNotNull null
            val min = p[2].toIntOrNull()?.coerceIn(0, 1439) ?: return@mapIndexedNotNull null
            val units = p[3].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return@mapIndexedNotNull null
            BasalSlot(
                id = unesc(p[0]).ifBlank { "slot_$idx" },
                label = unesc(p[1]),
                minuteOfDay = min,
                units = units,
                reminderEnabled = p.getOrNull(4) != "0"
            )
        }
    }

    /** Einstellungen als Zeilen "schluessel=wert". */
    fun therapyLines(t: TherapySettings): List<String> = listOf(
        "morningStartMin=${t.morningStartMin}", "noonStartMin=${t.noonStartMin}", "eveningStartMin=${t.eveningStartMin}",
        "carbFactor=${triple(t.carbFactor)}", "correctionFactor=${triple(t.correctionFactor)}", "targetMgDl=${triple(t.targetMgDl)}",
        "suggestionEnabled=${t.suggestionEnabled}", "correctionEnabled=${t.correctionEnabled}",
        "penStep=${t.penStep}", "maxDose=${num(t.maxDose)}",
        "bolusName=${esc(t.bolusName)}", "bolusPeakMin=${t.bolusPeakMin}", "bolusDurationMin=${t.bolusDurationMin}",
        "basalName=${esc(t.basalName)}", "basalMorning=${num(t.basalMorning)}", "basalEvening=${num(t.basalEvening)}",
        "basalDurationHours=${t.basalDurationHours ?: ""}",
        "showInChart=${t.showInChart}", "usdaEnabled=${t.usdaEnabled}",
        "minQuietCases=${t.minQuietCases}",
        "basalSchedule=${encodeBasalSchedule(t.basalSchedule)}"
    )

    fun parseTherapy(lines: List<String>): TherapySettings {
        val m = HashMap<String, String>()
        for (l in lines) {
            val i = l.indexOf('=')
            if (i > 0) m[l.substring(0, i)] = l.substring(i + 1)
        }
        val d = TherapySettings()
        return TherapySettings(
            noonStartMin = m["noonStartMin"]?.toIntOrNull() ?: d.noonStartMin,
            eveningStartMin = m["eveningStartMin"]?.toIntOrNull() ?: d.eveningStartMin,
            morningStartMin = m["morningStartMin"]?.toIntOrNull() ?: d.morningStartMin,
            carbFactor = doubles(m["carbFactor"]),
            correctionFactor = doubles(m["correctionFactor"]),
            targetMgDl = ints(m["targetMgDl"]),
            suggestionEnabled = m["suggestionEnabled"] == "true",
            correctionEnabled = m["correctionEnabled"] == "true",
            penStep = m["penStep"]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: d.penStep,
            maxDose = m["maxDose"]?.toDoubleOrNull(),
            bolusName = m["bolusName"]?.let { unesc(it) } ?: d.bolusName,
            bolusPeakMin = m["bolusPeakMin"]?.toIntOrNull() ?: d.bolusPeakMin,
            bolusDurationMin = m["bolusDurationMin"]?.toIntOrNull() ?: d.bolusDurationMin,
            basalName = m["basalName"]?.let { unesc(it) } ?: d.basalName,
            basalMorning = m["basalMorning"]?.toDoubleOrNull(),
            basalEvening = m["basalEvening"]?.toDoubleOrNull(),
            basalDurationHours = m["basalDurationHours"]?.toIntOrNull()?.takeIf { it in 8..72 },
            showInChart = m["showInChart"] != "false",
            usdaEnabled = m["usdaEnabled"] != "false",
            minQuietCases = m["minQuietCases"]?.toIntOrNull()?.coerceIn(1, 20) ?: d.minQuietCases,
            basalSchedule = parseBasalSchedule(m["basalSchedule"])
        )
    }
}
