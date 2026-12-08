package sample.data

import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Module

/** :data のパッケージ sample.data の定義を集める。 */
@Module
@ComponentScan("sample.data")
class DataModule
