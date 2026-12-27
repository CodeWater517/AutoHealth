package dev.autohealth.app

import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TrainingPresetsTest {
    private val date = LocalDate.of(2026, 12, 15)
    private fun record(name: String, daysAgo: Long = 0) = Entry(
        kind = Kind.Training, name = name, date = date.minusDays(daysAgo),
        sets = 3, reps = 8, amount = 60.0, rpe = 8.0, burn = 72.0, notes = "旧备注"
    )

    @Test fun sixSectionsAndUnambiguousNames() {
        val names = exercises.values.flatten()
        assertEquals(6, exercises.size)
        assertEquals(names.distinct(), names)
        assertTrue(names.containsAll(listOf("杠铃卧推", "高位下拉", "侧平举", "高脚杯深蹲", "死虫", "快走")))
        assertTrue(exercises.getValue("有氧").containsAll(listOf("跑步", "游泳", "步行", "跑步机", "动感单车")))
        assertTrue(matchesExercise("罗马尼亚硬拉", " rDl "))
        assertTrue(matchesExercise("杠铃卧推", "bench press"))
        assertTrue(matchesExercise("杠铃卧推", "胸部"))
        assertTrue(matchesExercise("俯卧撑", "掌上压"))
        assertTrue(matchesExercise("死虫", "核心"))
        assertTrue(matchesExercise("我的划船", "划船"))
        assertFalse(matchesExercise("哑铃卧推", "杠铃"))
        assertFalse(matchesExercise("跑步", "胸部"))
    }

    @Test fun pickerListsDoNotLeakFoodOrInventExercisesInHistory() {
        val rows = listOf(record("我的动作", 3), record("杠铃卧推", 1), record("杠铃卧推", 2),
            record("我的动作", 0), record("杠铃卧推", 3), record("米饭").copy(kind = Kind.Food))
        val index = TrainingIndex(rows)
        assertEquals(listOf("我的动作", "杠铃卧推"), index.recent)
        assertEquals(listOf("杠铃卧推", "我的动作"), index.frequent)
        assertTrue(index.recent.none { it == "米饭" })
        assertEquals(listOf("我的动作"), index.groups(listOf("我的动作")).values.flatten().distinct())
        assertEquals(listOf("我的动作"), index.groups(index.recent).getValue("常用").filter { it != "杠铃卧推" })
    }

    @Test fun previousUsesExactNameAndLatestEligibleDayAndTime() {
        val early = record("杠铃卧推", 1).copy(measuredTime = LocalTime.of(8, 0))
        val late = early.copy(measuredTime = LocalTime.of(15, 0), amount = 70.0)
        val candidates = listOf(record("卧推"), record("杠铃卧推"), early, late)
        val index = TrainingIndex(candidates)
        assertEquals(late, index.previous("杠铃卧推", false, date.minusDays(1)))
        assertNull(index.previous("杠铃卧推", true, date))
        assertNull(index.previous("杠铃卧推", false, date.minusDays(2)))
    }

    @Test fun onlyUsableActivePlansAreExposedAndMissingWeightIsUnknown() {
        fun plan(status: String) = StoredRecord("p", "plan",
            """{"title":"推拉","status":"$status","exercises":[{"name":"卧推","sets":3,"reps":8},
              {"name":"划船","sets":4,"reps":12,"weight":47.5},{"name":"卧推","sets":-1,"reps":2}]}""",
            1, false, false)
        val active = plan("active")
        val suggestions = activeMoves(listOf(active, plan("archived"), plan("draft"), active.copy(deleted = true),
            active.copy(rejected = true), active.copy(remoteData = "{}"), active.copy(data = "{")))
        assertEquals(listOf("卧推", "划船"), suggestions.map { it.name })
        assertNull(suggestions.first().amount)
        assertEquals(47.5, suggestions.last().amount!!, 0.0)
        val draft = RecordDraft.from(null, date)
        draft.selectExercise("卧推", false)
        draft.useTraining(suggestions.first())
        val result = draft.entry(Kind.Training, false, null)
        assertEquals("卧推", result.name)
        assertNull(result.amount)
        assertNull(result.volume)
        assertEquals(3, result.sets)
        assertEquals(8, result.reps)
    }

    @Test fun templateCopiesOnlyInputsAndRequiresExplicitSetCompletion() {
        val last = record("卧推", 3).copy(setDetails = listOf(SetDetail(52.5, 10, 8.0), SetDetail(60.0, 8)))
        val draft = RecordDraft.from(null, date)
        draft.update("notes", "今天")
        draft.selectExercise(last.name, false)
        val id = draft["id"]
        val session = draft["sessionId"]
        draft.useTraining(last.asTemplate())
        assertTrue(draft.completedSets().isEmpty())
        assertEquals(listOf(SetDetail(52.5, 10), SetDetail(60.0, 8)), draft.trainingRows())
        draft.toggleSet(1)
        val recorded = draft.entry(Kind.Training, false, null)
        assertEquals(id, recorded.id)
        assertEquals(session, recorded.sessionId)
        assertEquals(date, recorded.date)
        assertEquals("今天", recorded.notes)
        assertEquals(listOf(SetDetail(60.0, 8)), recorded.setDetails)
        assertEquals(1, recorded.sets)
        assertNull(recorded.burn)
        assertNull(recorded.rpe)
        assertEquals(recorded, readEntry(id, "workout", JSONObject(recorded.toData().toString())))
    }

    @Test fun editingAndRemovingSetsKeepsCompletionAttachedToRows() {
        val draft = RecordDraft.from(null, date)
        draft.selectExercise("卧推", false)
        draft.useTraining(record("卧推").asTemplate())
        assertEquals(3, draft.trainingRows().size)
        assertTrue(draft.completedSets().isEmpty())
        draft.toggleSet(2)
        draft.replaceSet(2, SetDetail(65.0, 6, 9.0))
        draft.replaceSet(1, null)
        assertEquals(listOf(SetDetail(65.0, 6, 9.0)), draft.completedSets())
        draft.replaceSet(2, SetDetail(70.0, 4))
        assertEquals(3, draft.trainingRows().size)
        assertEquals(1, draft.completedSets().size)
        draft.toggleSet(1)
        assertTrue(draft.completedSets().isEmpty())
        draft.selectExercise("动感单车", true)
        assertEquals("true", draft["cardio"])
        assertTrue(draft.trainingRows().isEmpty())
        assertTrue(draft["sets"].isBlank())
    }

    @Test fun unsupportedWeightStaysUnknownWhenEditingDeviceData() {
        val imported = record("卧推").copy(amount = null, source = "Health Connect", measuredTime = LocalTime.NOON)
        val draft = RecordDraft.from(imported, date)
        draft.update("notes", "更正")
        assertEquals(imported.copy(notes = "更正"), draft.entry(Kind.Training, false, imported))
        draft.update("amount", "0")
        val zero = draft.entry(Kind.Training, false, imported)
        assertEquals(0.0, zero.volume!!, 0.0)
        assertEquals("Health Connect", zero.source)
    }

    @Test fun cardioCopiesDurationDistanceButNotCalories() {
        val last = Entry(kind = Kind.Training, name = "越野跑", date = date.minusDays(1),
            duration = 22.5, distance = 4.0, burn = 197.0)
        val draft = RecordDraft.from(null, date)
        draft.selectExercise(last.name, true)
        draft.useTraining(last.asTemplate())
        val saved = draft.entry(Kind.Training, true, null)
        assertEquals(22.5, saved.duration!!, 0.0)
        assertEquals(4.0, saved.distance!!, 0.0)
        assertNull(saved.burn)
        assertTrue(saved.isCardio)
    }

    @Test fun unknownLoadDoesNotTurnIntoACompletedSelfWeightSet() {
        val draft = RecordDraft.from(null, date)
        draft.selectExercise("引体向上", false)
        draft.update("sets", "2")
        draft.update("reps", "10")
        draft.update("rpe", "8")
        draft.changeSetMode(true)
        assertTrue(draft.trainingRows().isEmpty())
        draft.changeSetMode(false)
        draft.update("amount", "0")
        draft.changeSetMode(true)
        assertEquals(List(2) { SetDetail(0.0, 10, 8.0) }, draft.trainingRows())
        assertTrue(draft.completedSets().isEmpty())
        draft.toggleSet(0)
        assertEquals(listOf(SetDetail(0.0, 10, 8.0)), draft.completedSets())
    }

    @Test fun keepOldRpeWhenJustEditingNotesAndClearStaleSummaryOnChanges() {
        val original = record("哑铃划船").copy(sets = 1, setDetails = listOf(SetDetail(30.0, 7, 8.25)))
        val draft = RecordDraft.from(original, date)
        draft.update("notes", "今天补记")
        assertEquals(original.copy(notes = "今天补记"), draft.entry(Kind.Training, false, original))
        draft.replaceSet(0, SetDetail(27.5, 6, 9.0))
        val changed = draft.entry(Kind.Training, false, original)
        assertNull(changed.amount)
        assertNull(changed.reps)
        assertNull(changed.rpe)
        assertEquals(165.0, changed.volume!!, 0.0)
        assertNull(parseSets("30 7 8.25"))
    }

    @Test fun limitsAndCompletedSubsetSurviveDraftRestore() {
        val draft = RecordDraft.from(null, date)
        draft.selectExercise("测试动作", false)
        draft.useTraining(record("测试动作").copy(sets = 500, reps = 10000).asTemplate())
        assertEquals(500, draft.trainingRows().size)
        draft.replaceSet(500, SetDetail(40.0, 10))
        assertEquals(500, draft.trainingRows().size)
        draft.toggleSet(499)
        val restored = RecordDraft(draft.fields.toMap())
        val entry = restored.entry(Kind.Training, false, null)
        assertEquals(listOf(SetDetail(60.0, 10000)), entry.setDetails)
        assertEquals(600000.0, entry.volume!!, 0.0)
        assertNull(parseSets(List(501) { "30 7" }.joinToString("\n")))
    }

    @Test fun presetsNeverBreakTheOriginalHistoryNameOrType() {
        val customTimed = Entry(kind = Kind.Training, name = "水中步行", duration = 43.0, date = date)
        val index = TrainingIndex(listOf(customTimed, record("卧推")))
        assertTrue(index.isCardio("水中步行"))
        assertTrue(index.isCardio("划船机"))
        assertFalse(index.isCardio("哑铃划船"))
        assertNull(index.previous("杠铃卧推", false, date))
        assertFalse(index.groups(listOf("水中步行", "卧推")).containsKey("常用"))
    }

    @Test fun sameDaySessionsRemainDistinctFromIndividualSegments() {
        val workout = record("卧推")
        val sessions = sessionsOn(listOf(
            workout.copy(sessionId = "a", measuredTime = LocalTime.of(9, 12)),
            workout.copy(sessionId = "a", measuredTime = LocalTime.of(9, 0)),
            workout.copy(sessionId = "b", measuredTime = LocalTime.of(21, 0)),
            workout.copy(sessionId = "c", date = date.minusDays(1)),
            workout.copy(kind = Kind.Food, sessionId = "d"),
            workout.copy(sessionId = null)
        ), date)
        assertEquals(setOf("a", "b"), sessions.keys)
        assertTrue(sessions.getValue("a").contains("09:00 卧推等 2 条"))
        assertTrue(sessions.getValue("b").contains("21:00 卧推"))
        assertNull(RecordDraft.from(workout, date).entry(Kind.Training, false, workout).sessionId)
    }

    @Test fun photoOrCoachProposalRequiresItsOwnConfirmationAndSession() {
        val proposal = record("深蹲").copy(sessionId = "source", sets = 1,
            source = "图片", setDetails = listOf(SetDetail(50.0, 8, 7.0)))
        val draft = RecordDraft.from(proposal, date, newTraining = true)
        assertNotEquals(proposal.sessionId, draft["sessionId"])
        assertTrue(draft.completedSets().isEmpty())
        draft.toggleSet(0)
        draft.update("sessionId", "selected")
        val saved = draft.entry(Kind.Training, false, proposal)
        assertEquals("selected", saved.sessionId)
        assertEquals(proposal.setDetails, saved.setDetails)
        assertEquals("图片", saved.source)
        val edit = RecordDraft.from(proposal, date)
        assertEquals(proposal, edit.entry(Kind.Training, false, proposal))
    }

    @Test fun latestAndFrequentShortcutsAreBoundedAndNewestWinsTies() {
        val rows = (0L..10L).flatMap { i -> listOf(record("动作$i", i), record("动作$i", i + 15)) }
        val index = TrainingIndex(rows.reversed())
        val expected = (0..7).map { "动作$it" }
        assertEquals(expected, index.recent)
        assertEquals(expected, index.frequent)
        assertEquals(11, index.names.size)
    }

    @Test fun templateSummaryNamesTheActualLoadAndReportsUnevenSets() {
        val training = record("卧推").copy(setDetails = List(3) { SetDetail(50.0, 10) })
        assertEquals("50 kg · 3 组 × 10 次", training.asTemplate().summary)
        val variable = training.copy(setDetails = listOf(SetDetail(52.5, 10), SetDetail(55.0, 8)))
        assertEquals("52.5–55 kg · 2 组 · 共 18 次", variable.asTemplate().summary)
        assertTrue(record("卧推").copy(amount = null).asTemplate().summary.startsWith("负重待补"))
    }

    @Test fun changingModesCannotCountUntickedTemplateSetsAsCompleted() {
        val draft = RecordDraft.from(null, date)
        draft.selectExercise("卧推", false)
        draft.useTraining(record("卧推").asTemplate())
        draft.toggleSet(1)
        draft.changeSetMode(false)
        assertTrue(draft["sets"].isEmpty())
        draft.changeSetMode(true)
        assertEquals(listOf(SetDetail(60.0, 8)), draft.completedSets())
        val existing = record("卧推").copy(setDetails = List(3) { SetDetail(60.0, 8) })
        val edit = RecordDraft.from(existing, date)
        edit.toggleSet(1)
        edit.changeSetMode(false)
        assertTrue(edit["sets"].isEmpty())
        edit.changeSetMode(true)
        assertEquals(2, edit.completedSets().size)
    }

    @Test fun quickChoicesShowAtMostThreePriorMovementsWithoutFutureLeakage() {
        val index = TrainingIndex(listOf(record("明日动作", -1), record("同名", -2).copy(amount = 200.0),
            record("同名", 4), record("第二", 2), record("第一", 1), record("第二", 3), record("此前", 5)))
        val shortcuts = index.shortcuts(date)
        assertEquals(listOf("第一", "第二", "同名"), shortcuts.map { it.name })
        assertEquals(60.0, shortcuts.last().amount!!, 0.0)
        assertTrue(index.shortcuts(date.minusDays(6)).isEmpty())
    }
}
