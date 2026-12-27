package dev.autohealth.app

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PhotoMealStorageTest {
    @Test fun reviewedPlateSavesAsOneEditableMealWithoutPhotoOrCaption() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, HealthDatabase::class.java).build()
        try {
            val rows = readPhotoFoods(JSONArray("""[
                {"name":"水煮鸡蛋","grams":100,"confidence":"high"},
                {"name":"西红柿","grams":50,"confidence":"medium"},
                {"name":"未知","grams":null,"confidence":"low"}
            ]"""))
            val restored = restoreRows(rows.saveRows())
            assertNull(restored.reviewedMeal()!!.protein)
            val confirmed = restored.take(2).mapIndexed { index, row ->
                val portion = requireNotNull(row.portion)
                row.copy(basis = if (index == 0) WEIGHED else ADJUSTED, portion = portion.copy(quantity = (if (index == 0) 50 else 100).toBigDecimal()))
            }
            val draft = RecordDraft.from(null, LocalDate.now())
            draft.applyMeal(requireNotNull(confirmed.reviewedMeal()))
            val entry = draft.entry(Kind.Food, false, null)
            val dao = db.dao()
            assertTrue(dao.prepare().operations.isEmpty())
            dao.edit(entry.id, entry.kind.wireName, entry.toData().toString(), false)
            val op = dao.prepare().operations.single()
            assertEquals("nutrition", op.kind)
            assertFalse(op.data.contains("jpeg") || op.data.contains("caption"))
            val detail = JSONObject(op.data).getJSONObject("foodDetail")
            val items = detail.getJSONArray("items")
            assertEquals(2, items.length())
            assertEquals("high", items.getJSONObject(0).getString("confidence"))
            assertEquals(100, items.getJSONObject(0).getInt("originalGrams"))
            assertEquals("50", items.getJSONObject(0).getJSONArray("grams").span())
            assertEquals("90–110", items.getJSONObject(1).getJSONArray("grams").span())
            assertEquals("93.7–97.3", detail.getJSONObject("ranges").getJSONArray("amount").span())
            val saved = readEntry(op.id, op.kind, JSONObject(op.data))
            assertEquals(95.5, saved.amount!!, 0.001)
            assertEquals(7.2, saved.protein!!, 0.001)
            assertEquals(4.5, saved.carbs!!, 0.001)
            assertEquals(5.5, saved.fat!!, 0.001)
            val reopened = RecordDraft.from(saved, saved.date)
            assertEquals(2, reopened.foodPortions().size)
            assertEquals(saved.foodDetail, reopened.currentFoodDetail())
            assertEquals(WEIGHED, restoreRows(items.toString()).first().basis)
        } finally {
            db.close()
        }
    }
}
