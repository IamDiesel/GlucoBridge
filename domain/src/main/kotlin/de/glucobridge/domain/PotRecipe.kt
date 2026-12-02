package de.glucobridge.domain

/*
 * TOPF-TEILER / REZEPT-GEWICHT (reine Logik):
 * Ein ganzer Topf / eine Auflaufform wird aus beliebig vielen Einzelzutaten zusammengestellt und mit dem
 * fertigen Gesamtgewicht (optional abzueglich Topf-Tara) verknuepft. Anschliessend werden einzelne Tellerportionen
 * nach Gewicht (g) oder Portionsanzahl (z. B. 1/4 Topf) anteilig berechnet.
 */

data class PotYieldNutrition(
    val carbsPer100g: Double,
    val sugarPer100g: Double?,
    val fiberPer100g: Double?,
    val fatPer100g: Double?,
    val proteinPer100g: Double?,
    val kcalPer100g: Double?,
    val totalCarbs: Double,
    val rawTotalGrams: Double,
    val yieldGrams: Double,
    val totalNutrition: MealNutrition
)

data class PotPortion(
    val portionGrams: Double,
    val fraction: Double,
    val carbs: Double,
    val nutrition: MealNutrition
)

object PotCalculator {
    /** Nettogewicht aus Voll- und Leergewicht (Tara), oder null bei ungueltiger Eingabe. */
    fun netWeightFromTare(fullGrams: Double, tareGrams: Double): Double? {
        if (!fullGrams.isFinite() || !tareGrams.isFinite()) return null
        if (tareGrams < 0.0) return null
        val net = fullGrams - tareGrams
        return net.takeIf { it > 0.0 && it.isFinite() }
    }

    /** Naehrwerte je 100 g des fertigen Topfes aus den Zutaten [items] und dem Endgewicht [yieldGrams]. */
    fun yieldPer100g(
        items: List<MealItem>,
        yieldGrams: Double,
        foodsById: Map<String, Food>,
        templatesById: Map<String, MealTemplate> = emptyMap()
    ): PotYieldNutrition? {
        if (items.isEmpty() || !yieldGrams.isFinite() || yieldGrams <= 0.0) return null
        val totalNut = ContextDetector.itemsNutrition(items, foodsById, templatesById)
        val rawWeight = Favorites.totalWeight(items)
        val per100 = yieldGrams / 100.0
        val carbs100 = (totalNut.carbs / per100).coerceIn(0.0, 100.0)
        return PotYieldNutrition(
            carbsPer100g = carbs100,
            sugarPer100g = totalNut.sugar?.let { (it / per100).coerceAtLeast(0.0) },
            fiberPer100g = totalNut.fiber?.let { (it / per100).coerceAtLeast(0.0) },
            fatPer100g = totalNut.fat?.let { (it / per100).coerceAtLeast(0.0) },
            proteinPer100g = totalNut.protein?.let { (it / per100).coerceAtLeast(0.0) },
            kcalPer100g = totalNut.kcal?.let { (it / per100).coerceAtLeast(0.0) },
            totalCarbs = totalNut.carbs,
            rawTotalGrams = rawWeight,
            yieldGrams = yieldGrams,
            totalNutrition = totalNut
        )
    }

    /** Berechnet eine Tellerportion anhand des gewogenen Gewichts [portionGrams]. */
    fun portionByGrams(
        items: List<MealItem>,
        yieldGrams: Double,
        portionGrams: Double,
        foodsById: Map<String, Food>,
        templatesById: Map<String, MealTemplate> = emptyMap()
    ): PotPortion? {
        if (!yieldGrams.isFinite() || yieldGrams <= 0.0 || !portionGrams.isFinite() || portionGrams <= 0.0) return null
        val y = yieldPer100g(items, yieldGrams, foodsById, templatesById) ?: return null
        return portionFromYield(y, portionGrams)
    }

    /** Berechnet eine Tellerportion anhand der Portionszahl im Topf ([totalPortions], z. B. 4 fuer 1/4 Topf). */
    fun portionByCount(
        items: List<MealItem>,
        yieldGrams: Double,
        totalPortions: Double,
        takePortions: Double = 1.0,
        foodsById: Map<String, Food>,
        templatesById: Map<String, MealTemplate> = emptyMap()
    ): PotPortion? {
        if (!totalPortions.isFinite() || totalPortions <= 0.0 || !takePortions.isFinite() || takePortions <= 0.0) return null
        return portionByGrams(items, yieldGrams, yieldGrams * (takePortions / totalPortions), foodsById, templatesById)
    }

    fun portionFromYield(yield: PotYieldNutrition, portionGrams: Double): PotPortion? {
        if (!portionGrams.isFinite() || portionGrams <= 0.0 || yield.yieldGrams <= 0.0) return null
        val fraction = portionGrams / yield.yieldGrams
        val nut = nutritionForPortion(yield, portionGrams)
        return PotPortion(portionGrams = portionGrams, fraction = fraction, carbs = nut.carbs, nutrition = nut)
    }

    /** Erzeugt die fertige [MealItem]-Position fuer den Teller mit festem Bezug auf [templateId] (falls gespeichert). */
    fun toPortionItem(
        name: String,
        portionGrams: Double,
        yield: PotYieldNutrition,
        templateId: String? = null
    ): MealItem = MealItem(
        name = name.trim().ifBlank { "Topf-Portion" },
        grams = portionGrams,
        carbsPer100g = yield.carbsPer100g,
        foodId = templateId?.takeIf { it.isNotEmpty() }?.let { MealItem.potRef(it) } ?: MealItem.POT_UNSAVED,
        cooked = false
    )

    /** Skaliert die gesamten Topf-Naehrwerte anteilig auf [portionGrams]. */
    fun nutritionForPortion(yield: PotYieldNutrition, portionGrams: Double): MealNutrition {
        if (!portionGrams.isFinite() || portionGrams <= 0.0 || yield.yieldGrams <= 0.0) {
            return MealNutrition(0.0, null, null, null, null, null)
        }
        val f = portionGrams / yield.yieldGrams
        val tot = yield.totalNutrition
        return MealNutrition(
            carbs = tot.carbs * f,
            sugar = tot.sugar?.let { it * f },
            fiber = tot.fiber?.let { it * f },
            fat = tot.fat?.let { it * f },
            protein = tot.protein?.let { it * f },
            kcal = tot.kcal?.let { it * f }
        )
    }
}
