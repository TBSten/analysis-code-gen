// N: kotlin-inject の KMP（iOS を含む）は Native 版では動かさない（RW-KIN-N2 は kmp-multi の JVM + JS）。B は build.bridge.gradle.kts、K は build.ksp.gradle.kts（ADR-037）
throw GradleException("kotlin-inject の KMP（iOS を含む）は Native 版では動かさない。kmp-multi を使うか、-Pacg.fixture.engine=bridge か ksp で動かす")
