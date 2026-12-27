package dev.autohealth.app

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FirstRunStorageTest {
    @Test fun skipCreatesNothingAndExistingProfileSurvives() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(app, HealthDatabase::class.java).build()
        try {
            val dao = db.dao()
            dao.createProfile("", "", null, "")
            assertTrue(dao.allRows().isEmpty())
            dao.createProfile("Sky", "171.5", 65.2, "体能提升")
            dao.createProfile("Other", "", null, "增肌")
            val rows = dao.prepare().operations
            assertEquals(3, rows.size)
            val profile = JSONObject(rows.single { it.id == PROFILE_ID }.data)
            assertEquals("Sky", profile.getString("name"))
            assertEquals("", profile.getString("birthday"))
            assertEquals("体能提升", JSONObject(rows.single { it.id == GOAL_ID }.data).getString("goal"))
            val weight = JSONObject(rows.single { it.kind == "health" }.data)
            assertEquals("体重", weight.getString("measure"))
            assertEquals(65.2, weight.getDouble("amount"), 0.001)
        } finally { db.close() }
    }
}
