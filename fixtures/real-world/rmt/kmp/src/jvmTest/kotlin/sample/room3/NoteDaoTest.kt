package sample.room3

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 生成された NoteDatabase_Impl・NoteDao_Impl・NoteDatabaseConstructor の actual で DAO を実行する。K・B で同じテストが通る（ADR-037）
class NoteDaoTest {
    private fun database(): NoteDatabase =
        Room
            .inMemoryDatabaseBuilder<NoteDatabase>(factory = { NoteDatabaseConstructor.initialize() })
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()

    @Test
    fun insertAndQuery() =
        runBlocking {
            val database = database()
            val dao = database.noteDao()
            assertTrue(dao.insert(Note(title = "b")) > 0)
            dao.insert(Note(title = "a"))
            assertEquals(listOf("a", "b"), dao.all().map { it.title })
            database.close()
        }
}
