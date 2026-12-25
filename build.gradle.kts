plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.dokka) apply false
}

allprojects {
    repositories {
        google()
        mavenCentral()
    }
}

subprojects {
    if (name in listOf("qs-kotlin")) {
        apply(plugin = "org.jetbrains.dokka")
    }
}

// -PtestJavaVersion=25 runs the JVM tests on that JDK. Compilation stays on the Java 17 toolchain,
// which the tests use when the property is not set.
val testJavaVersion = providers.gradleProperty("testJavaVersion")

subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        if (testJavaVersion.isPresent) {
            val toolchains = extensions.getByType<JavaToolchainService>()
            tasks.withType<Test>().configureEach {
                javaLauncher.set(
                    toolchains.launcherFor {
                        languageVersion.set(
                            testJavaVersion.map { JavaLanguageVersion.of(it.toInt()) }
                        )
                    }
                )
            }
        }
    }
}

tasks.register("docs") { dependsOn("dokkaGenerate") }
