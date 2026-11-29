package de.glucobridge.domain

/*
 * GAR- UND QUELLFAKTOREN (roh <-> gekocht/zubereitet, reine Logik):
 *
 * Wenn kein selbst gewogener Faktor vorliegt, schaetzt [CookingEstimator] den ueblichen
 * Gewichts-Ausbeutefaktor (Yield Factor = Gewicht zubereitet / Gewicht roh) anhand von
 * MRI/BLS/USDA-Referenzwerten. So lassen sich auch Markenprodukte (z. B. "Barilla Spaghetti")
 * nach dem Kochen sofort abschaetzen - mit klarer Kennzeichnung, bis einmal selbst gewogen wird.
 */

data class CookEstimate(
    val factor: Double,
    val category: String,
    val rangeMin: Double,
    val rangeMax: Double,
    val source: CookFactorSource = CookFactorSource.ESTIMATED
)

object CookingEstimator {
    private data class Rule(
        val keywords: List<String>,
        val category: String,
        val factor: Double,
        val rangeMin: Double,
        val rangeMax: Double,
        val minRawCarbs: Double
    )

    private val EXCLUDED_READY_WORDS = listOf(
        "dose", "glas", "abgetropft", "vorgekocht", "konserve", "zubereitet", "fertig", "suppe", "eintopf"
    ).map { FoodSearch.fold(it) }

    // Reihenfolge wichtig: spezifische Klassen vor allgemeinen Begriffen ("linsennudel" vor "linsen" / "nudel").
    private val RULES: List<Rule> = listOf(
        Rule(
            listOf("linsennudel", "kichererbsennudel", "erbsennudel", "bohnenpasta", "edamamenudel", "proteinpasta"),
            "Hülsenfrucht-Pasta (trocken)", 2.2, 1.9, 2.5, 35.0
        ),
        Rule(
            listOf("frische pasta", "frischteig", "gnocchi", "spaetzle", "schupfnudel", "tortellini", "ravioli", "maultasch"),
            "Frische Pasta / Spätzle", 1.25, 1.05, 1.45, 20.0
        ),
        Rule(
            listOf("reisnudel", "glasnudel", "mie nudel", "soba", "udon", "ramen"),
            "Asiatische Nudeln (trocken)", 2.6, 2.2, 3.0, 45.0
        ),
        Rule(
            listOf("vollkornspaghetti", "vollkornnudel", "vollkornpasta", "vollkornpenne", "vollkornfusilli", "dinkelpasta", "dinkelnudel"),
            "Vollkorn-/Dinkel-Pasta (trocken)", 2.2, 1.9, 2.5, 45.0
        ),
        Rule(
            listOf(
                "spaghetti", "penne", "fusilli", "rigatoni", "farfalle", "tagliatelle", "macaroni", "makkaroni",
                "lasagne", "tortiglioni", "linguine", "pappardelle", "orzo", "kritharaki", "spirelli", "hoernchen",
                "nudeln", "nudel", "pasta", "hartweizen"
            ),
            "Hartweizen-Pasta (trocken)", 2.3, 2.0, 2.6, 45.0
        ),
        Rule(
            listOf("naturreis", "vollkornreis", "wildreis", "schwarzer reis", "roter reis"),
            "Natur-/Wildreis (roh)", 2.4, 2.1, 2.8, 45.0
        ),
        Rule(
            listOf(
                "basmatireis", "basmati", "jasminreis", "jasmin", "risottoreis", "risotto", "arborio", "carnaroli",
                "milchreis", "sushireis", "parboiled", "langkornreis", "rundkornreis", "klebereis", "reis"
            ),
            "Weißer Reis (roh)", 2.7, 2.3, 3.1, 50.0
        ),
        Rule(listOf("couscous", "kuskus"), "Couscous (trocken)", 2.6, 2.3, 3.0, 50.0),
        Rule(listOf("bulgur"), "Bulgur (trocken)", 2.7, 2.4, 3.1, 50.0),
        Rule(listOf("quinoa"), "Quinoa (roh)", 2.8, 2.4, 3.2, 45.0),
        Rule(listOf("hirse", "goldhirse", "teff"), "Hirse (roh)", 2.8, 2.5, 3.2, 50.0),
        Rule(listOf("polenta", "maisgriess", "weizengriess", "griess", "dinkelgriess"), "Polenta / Grieß (trocken)", 3.5, 3.0, 4.2, 50.0),
        Rule(listOf("buchweizen"), "Buchweizen (roh)", 2.5, 2.2, 2.9, 45.0),
        Rule(listOf("graupen", "rollgerste", "gerste", "dinkelkorn", "gruenkern", "emmer", "einkorn", "haferkoerner"), "Getreidekörner (roh)", 2.5, 2.2, 2.9, 45.0),
        Rule(listOf("haferflocken", "dinkelflocken", "haferkleie", "porridge"), "Flocken / Porridge", 3.2, 2.5, 4.0, 40.0),
        Rule(
            listOf("rote linsen", "gelbe linsen", "belugalinsen", "berg", "linsen", "kichererbse", "kidneybohne", "bohne", "erbsen", "mungbohne"),
            "Hülsenfrüchte (trocken)", 2.3, 2.0, 2.6, 35.0
        ),
        Rule(
            listOf("pommes", "wedges", "kartoffelecken", "kroketten", "bratkartoffel", "ofenkartoffel"),
            "Kartoffeln (Ofen / Fritteuse)", 0.72, 0.60, 0.85, 15.0
        ),
        Rule(
            listOf("kartoffelpueree", "kartoffelbrei", "kloessmehl", "kartoffelflocken"),
            "Püree-/Kloßpulver (trocken)", 4.5, 3.8, 5.2, 50.0
        ),
        Rule(listOf("suesskartoffel"), "Süßkartoffel (gegart)", 0.95, 0.88, 1.05, 12.0),
        Rule(
            listOf("kartoffel", "salzkartoffel", "pellkartoffel", "drillinge", "festkochend", "mehligkochend"),
            "Kartoffeln (gekocht)", 1.0, 0.92, 1.05, 10.0
        ),
        Rule(
            listOf("broccoli", "brokkoli", "blumenkohl", "karotte", "moehre", "zucchini", "kuerbis", "spinat", "rosenkohl", "spargel", "aubergine", "paprika", "gemuese"),
            "Gemüse (gegart)", 0.9, 0.80, 1.02, 0.0
        )
    )

    private val AI_NUMBER = Regex("""\d+(?:[.,]\d+)?""")

    /** Schaetzt einen ueblichen Garfaktor anhand von Name und Roh-KH/100g; null, wenn bereits gegart/Fertiggericht oder unbekannt. */
    fun estimate(name: String, rawCarbsPer100g: Double): CookEstimate? {
        if (name.isBlank() || !rawCarbsPer100g.isFinite() || rawCarbsPer100g < 0.0) return null
        if (FoodMatcher.prepOf(name) == Prep.COOKED) return null
        val folded = FoodSearch.fold(name)
        if (EXCLUDED_READY_WORDS.any { it in folded }) return null

        val words = folded.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val rule = RULES.firstOrNull { r ->
            r.keywords.any { kw ->
                val fkw = FoodSearch.fold(kw)
                if (' ' in fkw) fkw in folded else words.any { it == fkw || fkw in it }
            }
        } ?: return null

        if (rawCarbsPer100g < rule.minRawCarbs) return null
        return CookEstimate(rule.factor, rule.category, rule.rangeMin, rule.rangeMax, CookFactorSource.ESTIMATED)
    }

    /** Leitet einen Referenzfaktor aus einem gegarten Geschwister-Eintrag (z. B. BLS/Schweizer DB) ab. */
    fun estimateFromSibling(rawCarbsPer100g: Double, cookedSibling: Food): CookEstimate? {
        if (!rawCarbsPer100g.isFinite() || rawCarbsPer100g <= 0.0) return null
        if (!cookedSibling.carbsPer100g.isFinite() || cookedSibling.carbsPer100g <= 0.0) return null
        val factor = rawCarbsPer100g / cookedSibling.carbsPer100g
        if (!factor.isFinite() || factor !in 0.4..5.0) return null
        return CookEstimate(
            factor = Math.round(factor * 100.0) / 100.0,
            category = cookedSibling.source.label(),
            rangeMin = factor,
            rangeMax = factor,
            source = CookFactorSource.REFERENCE
        )
    }

    /** Liest den numerischen Faktor aus einer On-Device-KI-Antwort (plausibel 0,5..5,0). */
    fun parseAiFactor(text: String): Double? {
        val m = AI_NUMBER.find(text) ?: return null
        val v = m.value.replace(',', '.').toDoubleOrNull() ?: return null
        return v.takeIf { it.isFinite() && it in 0.5..5.0 }?.let { Math.round(it * 100.0) / 100.0 }
    }
}
