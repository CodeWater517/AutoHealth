package dev.autohealth.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CoachInputTest {
    private val today = LocalDate.of(2026, 12, 27)
    private fun draft(text: String) = quickEntry(text, today)

    @Test fun speechEditsOnlyTheSelectionAndRejectsOversizeResults() {
        val draft = TextFieldValue("今早体重66公斤", TextRange(6, 4))
        val next = requireNotNull(insertSpeech(draft, "68.5", 10))
        assertEquals("今早体重68.5公斤", next.text)
        assertEquals(TextRange(8), next.selection)
        assertNull(insertSpeech(draft, "68.5", 9))
        assertNull(insertSpeech(draft, "", 10))
        assertEquals("今天跑步", insertSpeech(TextFieldValue("今天", TextRange(2)), "跑步", 10)?.text)
    }

    @Test fun handlesCommonSpokenPhrasesWithoutInventingAMeasurementTime() {
        val measured = requireNotNull(draft("帮我记一下今天早上空腹体重是72.5公斤。"))
        assertEquals(72.5, measured.amount)
        assertEquals("早上空腹", measured.notes)
        assertNull(measured.measuredTime)
        val food = requireNotNull(draft("我今天早上吃了两个鸡蛋、一杯牛奶，还有一根香蕉。"))
        assertEquals("早餐", food.meal)
        assertEquals("两个鸡蛋、一杯牛奶,还有一根香蕉", food.name)
        assertNull(food.amount)
        assertEquals("晚餐", draft("昨晚晚饭吃了鱼")?.meal)
        val run = requireNotNull(draft("昨天晚上跑了五公里，用了二十八分钟"))
        assertEquals(today.minusDays(1), run.date)
        assertEquals("跑步", run.name)
        assertEquals(5.0, run.distance)
        assertEquals(28.0, run.duration)
        val strength = requireNotNull(draft("做了卧推六十公斤三组每组十次"))
        assertEquals(3, strength.sets)
        assertEquals(60.0, strength.amount)
        assertEquals(10, strength.reps)
        assertNull(draft("周一跑了五公里，用了二十八分钟"))
        assertNull(draft("跑步一百二十分钟"))
        assertNull(draft("晚饭吃了牛肉，跑步30分钟"))
    }

    @Test fun questionsAndNegationsDoNotTriggerTheHistoryPicker() {
        for (message in listOf("补充蛋白质需要多少", "补充维生素", "需要修改训练吗", "早餐改成牛奶好吗？",
            "还有一根香蕉吗", "不要加50克米饭", "加一个训练计划", "还有一次会议", "不要修改记录", "把计划改为每周三天", "如果把卧推改成深蹲会怎样")) {
            assertFalse(message, requestsEdit(message))
        }
        for (message in listOf("还有一根香蕉", "加 50 克米饭", "午餐还漏了一根香蕉", "帮我更正昨天的训练", "体重改成 60kg", "备注：有点累")) {
            assertTrue(message, requestsEdit(message))
        }
    }

    @Test fun addExactPortionToAnUnmodifiedMealOnly() {
        val rice = listOf(FoodPortion(foodByName.getValue("米饭"))).estimate()
        val item = Entry(kind = Kind.Food, meal = "午餐", date = today, notes = "原文", name = rice.name,
            amount = rice.kcal, protein = rice.protein, fat = rice.fat, carbs = rice.carbs, source = FOOD_SOURCE)
        val edited = supplement(item, "午餐还漏了一根香蕉")
        assertEquals("米饭 1碗、香蕉 1根", edited.name)
        assertEquals(284.0, edited.amount)
        assertEquals(item.id, edited.id)
        assertEquals(item.notes, edited.notes)
        assertEquals(item.meal, edited.meal)
        assertEquals("米饭 1.5碗", supplement(item, "还有半碗米饭").name)
        assertEquals("米饭 200g", supplement(item, "加50克米饭").name)
        for (msg in listOf("早餐还漏了一根香蕉", "还有一杯牛奶", "还有一杯米饭", "加50000克米饭", "不加一碗米饭")) {
            assertEquals(msg, item, supplement(item, msg))
        }
        val corrected = item.copy(amount = 100.0)
        assertEquals(corrected, supplement(corrected, "加一根香蕉"))
    }

    @Test fun recognizesCompleteMeasurementsWithUnitsOnly() {
        val item = requireNotNull(draft("昨天体重 70.5 kg"))
        assertEquals(today.minusDays(1), item.date)
        assertEquals(70.5, item.amount)
        assertEquals("静息心率", draft("今天静息心率 63 次/分")?.measure)
        assertEquals("步数", draft("记录步数 5010 步")?.measure)
        for (text in listOf("体重 70 斤", "体重-70kg", "体重70", "体脂率110%", "睡眠时长25小时",
            "明天体重70kg", "体重70kg，腰围80cm", "昨天体重70kg吗", "步数 1.5步", "体重0kg")) {
            assertNull(text, draft(text))
        }
    }

    @Test fun mealDoesNotInventAmounts() {
        val entry = requireNotNull(draft("今天午餐吃了米饭和鸡蛋"))
        assertEquals("米饭和鸡蛋",entry.name)
        assertEquals("午餐", entry.meal)
        assertNull(entry.amount)
        assertEquals(300.0, draft("记录早餐 燕麦 300千卡")?.amount)
        for (q in listOf("早餐吃什么", "早餐没有吃鸡蛋", "午餐吃了吗", "晚餐想吃鸡蛋", "昨天晚餐怎么样？", "今天不要记录晚餐")) {
            assertNull(q, draft(q))
        }
    }

    @Test fun liftsAndTimedMovementsAreDistinct() {
        val entry = requireNotNull(draft("杠铃卧推60公斤3组每组10次"))
        assertEquals(60.0,entry.amount)
        assertEquals(3,entry.sets)
        assertEquals(10,entry.reps)
        assertNotNull(entry.sessionId)
        val timed = requireNotNull(draft("昨天跑步30分钟，5公里"))
        assertTrue(timed.isCardio)
        assertEquals(5.0, timed.distance)
        assertNull(draft("卧推30分钟"))
        assertNull(draft("计划跑步30分钟"))
        assertNull(draft("跑步30分钟游泳10分钟"))
        assertNull(draft("杠铃卧推60公斤3组0次"))
    }

    @Test fun supplementRetainsRecordIdentityAndProtectsExistingFields() {
        val item = requireNotNull(draft("杠铃卧推60kg3组10次"))
        val edited = supplement(item, "负重改成65公斤")
        assertEquals(item.copy(amount = 65.0),edited)
        val different = item.copy(setDetails = listOf(SetDetail(50.0,10),SetDetail(60.0,8)))
        assertEquals(different,supplement(different,"重量改成55kg"))
        assertEquals(item,supplement(item,"上次其实是60kg，这次70kg"))
        val note = item.copy(notes = "原文")
        assertEquals("原文\n右肩有点累",supplement(note,"补充备注：右肩有点累").notes)
        val food = requireNotNull(draft("早餐鸡蛋100千卡"))
        assertEquals(120.0, supplement(food,"热量改为120千卡").amount)
        assertEquals(food, supplement(food,"还有一杯牛奶"))
    }
}
