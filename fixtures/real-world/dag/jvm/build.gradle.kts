// N: Dagger / Hilt の Native 書き直し版は任意で、まだ無い（RW-DAG-N1）。B は build.bridge.gradle.kts、K は build.ksp.gradle.kts（ADR-037）
throw GradleException("Dagger / Hilt の Native 書き直し版はまだ無い（RW-DAG-N1、任意）。-Pacg.fixture.engine=bridge か ksp で動かす")
