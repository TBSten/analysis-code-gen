// N: Dagger / Hilt は Native に書き直さない（ADR-019）。B は build.bridge.gradle.kts、K は build.ksp.gradle.kts
throw GradleException("Hilt の Native 書き直し版は作らない（ADR-019）。-Pacg.fixture.engine=bridge か ksp で動かす")
