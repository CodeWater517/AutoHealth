package dev.autohealth.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PhotoFoodsTest {
    private fun food(name: String, weight: Number?, certainty: String = "high") =
        JSONObject().put("name", name).put("grams", weight ?: JSONObject.NULL).put("confidence", certainty)

    @Test fun adjustIndividualFoodsAndRoundOnlyTotals() {
        val rows = readPhotoFoods(JSONArray(listOf(food("白米饭", 150), food("烤鸡胸肉", 150),
            food("水煮西兰花", 100), food("菜籽油", 10))))
        val restored = restoreRows(rows.saveRows())
        val fill = restored.reviewedMeal()!!
        assertEquals(listOf(565.9, 52.5, 50.1, 16.1), listOf(fill.kcal, fill.protein, fill.carbs, fill.fat))
        val rice = restored.first().portion!!
        val adjusted = listOf(restored.first().copy(basis = ADJUSTED, portion = rice.copy(quantity = 100.toBigDecimal()))) + restored.drop(1)
        val draft = RecordDraft.from(null, LocalDate.now())
        draft.applyMeal(adjusted.reviewedMeal()!!)
        assertEquals("500.9", draft["amount"])
        assertEquals("51.3", draft["protein"])
        assertEquals(FOOD_SOURCE, draft.foodSource())
        assertEquals(4, draft.foodPortions().size)
        assertEquals("米饭 100g", draft.foodPortions().first().label)
    }

    @Test fun uncertainUnknownOrUnweighedItemsNeverCountAsZero() {
        val rows = readPhotoFoods(JSONArray(listOf(food("西红柿", 80), food("鸡肉", 50), food("苹果", null),
            food("鸡蛋", 50), food("麻婆豆腐", 80), food("米饭", 100, "low"))))
        assertEquals(1, rows.count { it.portion != null })
        assertEquals(14.4, rows.plateEstimate()!!.kcal!!, 0.001)
        val manual = restoreRows(rows.saveRows()).reviewedMeal()!!
        assertTrue(manual.name.contains("麻婆豆腐 80g"))
        assertNull(manual.kcal)
        assertNull(manual.protein)
        assertEquals("烤鸡腿肉 50g", rows[1].select(foodByName.getValue("烤鸡腿肉")).label)
        assertNull(emptyList<PhotoFood>().reviewedMeal())
    }

    @Test fun repeatedLabelsCombineAndRemainEditable() {
        val rows = readPhotoFoods(JSONArray(listOf(food("水煮蛋", 50), food("水煮鸡蛋", 50),
            food("全脂牛奶", 250))))
        val fill = rows.reviewedMeal()!!
        assertEquals("水煮鸡蛋 100g、全脂牛奶 250ml", fill.name)
        assertEquals(fill.copy(foodDetail = null), parsePortions(fill.name).estimate())
        assertEquals(307.5, fill.kcal!!, 0.001)
        assertNull(readPhotoFoods(JSONArray(listOf(food("香蕉", 9999), food("香蕉", 2)))).reviewedMeal())
    }

    @Test fun malformedMassIsRejected() {
        listOf(-1, 0, 0.001, 10001).forEach {
            assertTrue(runCatching { readPhotoFoods(JSONArray(listOf(food("香蕉", it)))) }.isFailure)
        }
    }

    @Test fun rangesNarrowWithCorrectionAndCollapseOnlyWhenWeighed() {
        val row = readPhotoFoods(JSONArray(listOf(food("米饭", 100)))).single()
        assertEquals(listOf("80", "100", "120"), row.weights()!!.map { it.short() })
        val changed = row.copy(portion = row.portion!!.copy(quantity = 80.toBigDecimal()), basis = ADJUSTED)
        val weighed = changed.copy(basis = WEIGHED)
        assertEquals(listOf("72", "80", "88"), changed.weights()!!.map { it.short() })
        assertEquals(listOf("80", "80", "80"), weighed.weights()!!.map { it.short() })
        val item = restoreRows(listOf(weighed).saveRows()).single()
        assertEquals("100", item.originalGrams!!.short())
        assertEquals("104", listOf(item).nutrientRanges()!!.getJSONArray("amount").span())
        assertEquals(WEIGHED, item.basis)
    }

    @Test fun allPresetsHaveOrderedBoundsAndPreserveTheReference() {
        foodByName.values.forEach { preset ->
            for (mass in listOf(0.01, 67.25, 9999.99, 10000)) {
                val rows = readPhotoFoods(JSONArray(listOf(food(preset.name, mass))))
                val fields = rows.plateEstimate()!!.fields
                val ranges = rows.nutrientRanges()!!
                for (key in listOf("amount","protein","carbs","fat")) {
                    val triple = ranges.getJSONArray(key)
                    assertEquals(fields[key], fmt(triple.getDouble(1)))
                    assertTrue(triple.getDouble(0) <= triple.getDouble(1))
                    assertTrue(triple.getDouble(1) <= triple.getDouble(2))
                }
                val massBounds = rows.single().weights()!!
                assertTrue(massBounds.first().signum() > 0 && massBounds.last() <= 10000.toBigDecimal())
            }
        }
    }

    @Test fun partialAndManualRecordsNeverUseASubtotalAsTheMeal() {
        val rows = readPhotoFoods(JSONArray(listOf(food("白饭", 125), food("凉菜", null, "low"))))
        val draft = RecordDraft.from(null, LocalDate.now())
        draft.applyMeal(rows.reviewedMeal()!!)
        val partial = JSONObject(draft.currentFoodDetail()!!)
        assertFalse(partial.getBoolean("complete"))
        assertFalse(partial.has("ranges"))
        assertTrue(partial.getJSONArray("items").getJSONObject(0).has("ranges"))
        assertNull(draft.number("amount"))
        draft.update("amount", "220")
        assertTrue(JSONObject(draft.currentFoodDetail()!!).getBoolean("manualTotals"))
        val saved = draft.entry(Kind.Food, false, null)
        val copy = readEntry(saved.id, "nutrition", saved.toData())
        assertEquals(220.0, copy.amount!!, 0.0)
        assertEquals("凉菜", restoreRows(JSONObject(copy.foodDetail!!).getJSONArray("items").toString())[1].name)
        assertFalse(saved.copy(foodDetail = null).toData().has("foodDetail"))
    }

    @Test fun repeatedItemsKeepSeparateEvidenceAfterSyncAndEditing() {
        val rows = readPhotoFoods(JSONArray(listOf(food("米饭", 25), food("白饭", 75))))
        val fill = rows.reviewedMeal()!!
        val detail = JSONObject(fill.foodDetail!!)
        assertEquals(2, detail.getJSONArray("items").length())
        assertEquals("米饭 100g", fill.name)
        assertEquals("104–156", detail.getJSONObject("ranges").getJSONArray("amount").span())
        val draft = RecordDraft.from(null, LocalDate.now())
        draft.applyMeal(fill)
        draft.update("notes","备注")
        assertEquals(fill.foodDetail, draft.currentFoodDetail())
        draft.update("protein","30")
        assertTrue(JSONObject(draft.currentFoodDetail()!!).getBoolean("manualTotals"))
        draft.update("protein",fill.fields.getValue("protein"))
        assertFalse(JSONObject(draft.currentFoodDetail()!!).getBoolean("manualTotals"))
    }
}
