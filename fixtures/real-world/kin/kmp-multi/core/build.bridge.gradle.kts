// :core は Processor を使わない（@Inject の型と @Scope だけを持つ。生成するのは :app）。N・B・K で同じ
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain.dependencies {
            api(rw.kotlinInject.runtimeKmp)
        }
    }
}
