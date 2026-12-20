import dev.detekt.gradle.extensions.DetektExtension

plugins { alias(libs.plugins.detekt) }

dependencies {
    implementation(libs.jdbi3.core)
    testImplementation(libs.archunit)
    testImplementation(libs.mockito.core)
    testImplementation(libs.testcontainers.oracle)
    testRuntimeOnly(libs.ojdbc11)
    testRuntimeOnly(libs.slf4j.simple)
    detektPlugins(project(":detekt-rules"))
}

extensions.configure<DetektExtension> {
    buildUponDefaultConfig.set(true)
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
}

// The database the integration tests reached is an input: a cached pass against another one proves nothing.
tasks.test { inputs.property("oracleUrl", providers.environmentVariable("ORACLE_JDBC_URL").orElse("")) }
