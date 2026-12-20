import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.detekt) apply false
}

val junit = libs.junit.jupiter
val junitLauncher = libs.junit.launcher

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")

    extensions.configure<KotlinJvmProjectExtension> {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
            allWarningsAsErrors.set(true)
        }
    }
    extensions.configure<JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    dependencies {
        "testImplementation"(junit)
        "testRuntimeOnly"(junitLauncher)
    }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        maxHeapSize = "768m"
        testLogging { exceptionFormat = TestExceptionFormat.FULL }
    }
}
