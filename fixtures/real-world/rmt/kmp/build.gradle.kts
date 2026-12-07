// N: Room 3 は Native に書き直さない（processors.toml の native = "none"、ADR-161）。B は build.bridge.gradle.kts、K は build.ksp.gradle.kts
throw GradleException("Room 3 の Native 書き直し版は作らない（ADR-161）。-Pacg.fixture.engine=bridge か ksp で動かす")
