package sample.hilt.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.EntryPointAccessors
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 生成された Hilt_SampleApp・集約された Singleton コンポーネントで :lib と :app のモジュールを注入できる実行時テスト（Robolectric）。K・B で同じテストが通る
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HiltRuntimeTest {
    @Test
    fun applicationIsHilt() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(app is SampleApp)
        assertEquals("Hilt_SampleApp", app.javaClass.superclass.simpleName)
    }

    @Test
    fun injectsModulesFromLibAndApp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val useCase = EntryPointAccessors.fromApplication(app, AppEntryPoint::class.java).greetingUseCase()
        assertEquals("Hello, Hilt! (at 1700000000)", useCase.message("Hilt"))
    }
}
