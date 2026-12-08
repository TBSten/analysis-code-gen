// N: Koin Annotations と cream.kt の Native 書き直し版（real-world-ports:koin・cream、ADR-037・079）。
// -Pacg.fixture.mix=KOI:native,CRM:bridge のように指定した Processor は、Native ではなく元の KSP Processor を Bridge で動かす（RW-CMB-02）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

val mix: Map<String, String> =
    providers
        .gradleProperty("acg.fixture.mix")
        .orNull
        .orEmpty()
        .split(",")
        .filter { it.isNotBlank() }
        .associate { it.substringBefore(":").trim() to it.substringAfter(":").trim() }

fun engineOf(id: String): String =
    (mix[id] ?: "native").also { require(it == "native" || it == "bridge") { "acg.fixture.mix の $id は native か bridge: $it" } }

analysisCodeGen {
    sourceSets {
        main {
            if (engineOf("KOI") == "native") processor(rw.koin.native) else processor(rw.koin.compiler)
            if (engineOf("CRM") == "native") processor(rw.cream.native) else processor(rw.cream.ksp)
        }
    }
}

dependencies {
    implementation(rw.koin.core)
    implementation(rw.koin.annotations)
    implementation(rw.cream.runtime)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
