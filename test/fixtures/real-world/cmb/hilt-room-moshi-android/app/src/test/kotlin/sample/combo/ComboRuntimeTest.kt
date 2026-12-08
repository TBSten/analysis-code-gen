package sample.combo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.EntryPointAccessors
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

// Hilt の注入・Room の DAO・Moshi の JSON が 1 つの Compilation で一緒に動く実行時テスト（Robolectric）。K・B で同じテストが通る
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComboRuntimeTest {
    private val repository: UserRepository
        get() = EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<Application>(), AppEntryPoint::class.java).userRepository()

    @Test
    fun importsJsonIntoRoomAndExportsItAgain() {
        repository.importJson("""[{"name":"Bob","age":30},{"name":"Alice","age":20}]""")
        assertEquals("""[{"name":"Alice","age":20},{"name":"Bob","age":30}]""", repository.exportJson())
    }

    @Test
    fun injectsTheSameRepositoryGraph() {
        assertEquals("[]", repository.exportJson())
    }
}
