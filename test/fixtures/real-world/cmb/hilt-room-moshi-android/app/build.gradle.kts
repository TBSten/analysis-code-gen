// N: Hilt・Room・Moshi の Native 書き直し版との組み合わせは作らない（Room は書き直さない。ADR-019）。B は build.bridge.gradle.kts、K は build.ksp.gradle.kts
throw GradleException("このサンプルに Native 版は無い。-Pacg.fixture.engine=bridge か ksp で動かす")
