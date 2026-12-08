package sample.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 生成された AppDatabase_Impl・UserDao_Impl で DAO を実行する、instrumented ではない実行時テスト（Robolectric）。K・B で同じテストが通る（ADR-037）
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomDaoTest {
    private lateinit var database: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertAndQuery() {
        val dao = database.userDao()
        val id = dao.insert(User(name = "Bob", age = 30))
        dao.insert(User(name = "Alice", age = 20))
        assertTrue(id > 0)
        assertEquals(listOf("Alice", "Bob"), dao.all().map { it.name })
    }

    @Test
    fun queryWithParameter() {
        val dao = database.userDao()
        dao.insert(User(name = "Alice", age = 20))
        dao.insert(User(name = "Bob", age = 30))
        assertEquals(listOf("Bob"), dao.olderThan(25).map { it.name })
    }
}
