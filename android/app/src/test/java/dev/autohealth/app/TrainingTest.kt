package dev.autohealth.app

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class TrainingTest {
    // Same fixture as the backend analytics test, including a date-only reading.
    @Test fun dashboardMatchesServerForSevenAndThirtyDays() {
        val day = LocalDate.of(2026, 12, 9)
        val rows = listOf(
            Entry(kind = Kind.Training, name = "squat", date = day,
                setDetails = listOf(SetDetail(50.0, 5), SetDetail(55.0, 4, 7.0))),
            Entry(kind = Kind.Training, name = "run", date = day, duration = 20.0, distance = 3.0),
            Entry(kind = Kind.Training, name = "bench", date = day.minusDays(7),
                amount = 10.0, sets = 3, reps = 5)
        )
        for ((days, kg) in listOf(7 to 470.0, 30 to 620.0)) {
            val recent = rows.filter { it.date in periodDates(day, days) }
            assertEquals(kg, recent.filterNot { it.isCardio }.total { it.volume }.value!!, .001)
            assertEquals(if (days == 7) 1 else 2, recent.map { it.date }.distinct().size)
        }
        val readings = listOf(
            Entry(kind = Kind.Health, name = "体重", date = day, amount = 90.0),
            Entry(kind = Kind.Health, name = "体重", date = day, amount = 70.0,
                measuredTime = java.time.LocalTime.of(6, 30))
        )
        assertEquals(70.0, readings.sortedWith(healthMeasurementOrder).first().amount!!, .001)
        val foods = listOf(
            Entry(kind = Kind.Food, name = "milk", date = day, amount = 130.0, protein = 3.0),
            Entry(kind = Kind.Food, name = "egg", date = day, amount = 70.0, protein = 6.0)
        )
        assertEquals(200.0, foods.total { it.amount }.value!!, .001)
        assertEquals(9.0, foods.total { it.protein }.value!!, .001)
        assertNull(foods.total { it.carbs }.value)
        assertNull(foods.total { it.fat }.value)
        assertEquals(Total(0.0, true), (foods + foods.first().copy(fat = 0.0)).total { it.fat })
    }

    @Test fun notesEditRetainsImportedDetails() {
        val workout = Entry(kind = Kind.Training, name = "划船", date = LocalDate.now(),
            measuredTime = java.time.LocalTime.of(15, 40), distance = 1.5, amount = 45.0,
            rpe = 8.0, reps = 10, sets = 1, setDetails = listOf(SetDetail(45.0, 10, 8.0)))
        val meal = Entry(kind = Kind.Food, name = "早餐", date = workout.date, measuredTime = workout.measuredTime)
        for (row in listOf(workout, meal)) {
            val draft = RecordDraft.from(row, row.date)
            draft.update("notes", "修改备注")
            assertEquals(row.copy(notes = "修改备注"), draft.entry(row.kind, false, row))
        }
    }

    @Test fun variableSetsAndOptionalEffort() {
        val details = parseSets("60 10\n60 9\n60 8 9")!!
        assertEquals(3, details.size)
        assertNull(details.first().rpe)
        assertEquals(9.0, details.last().rpe!!, .001)
        val row = Entry(kind=Kind.Training, date=LocalDate.now(), name="卧推", setDetails=details)
        assertEquals(1620.0, row.volume!!, .001)
        assertEquals(details, parseSets(details.setText()))
        assertNull(parseSets("0 -1"))
        assertNull(parseSets("60 11 10.5"))
        assertNull(parseSets("NaN 11"))
        assertNull(parseSets(""))
    }
}
