package sample.app

import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Module
import sample.data.DataModule

/** :data の DataModule を取り込み、:app の定義を集める。 */
@Module(includes = [DataModule::class])
@ComponentScan("sample.app")
class AppModule
