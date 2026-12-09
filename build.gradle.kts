import com.github.benmanes.gradle.versions.updates.DependencyUpdatesTask
import de.undercouch.gradle.tasks.download.Download


plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.mokoResources) apply false
    alias(libs.plugins.licenseManager) apply false
    alias(libs.plugins.licenseReport) apply false
    alias(libs.plugins.ktlint) apply false

    alias(libs.plugins.download)
    alias(libs.plugins.detekt)
    alias(libs.plugins.versions)
}

// ===== Gradle Dependency Check =====
// ./gradlew dependencyUpdates -Drevision=release
// ./gradlew dependencyUpdates -Drevision=release --refresh-dependencies
tasks.withType<DependencyUpdatesTask> {
    rejectVersionIf {
        isNonStable(
            version = candidate.version,
            includeStablePreRelease = false
        )
    }
}

fun isNonStable(version: String, includeStablePreRelease: Boolean): Boolean {
    val stablePreReleaseKeyword = listOf("RC", "BETA").any { version.uppercase().contains(it) }
    val stableKeyword = listOf("RELEASE", "FINAL", "GA").any { version.uppercase().contains(it) }
    val regex = "^[0-9,.v-]+$".toRegex()
    val isStable = if (includeStablePreRelease) {
        stableKeyword || regex.matches(version) || stablePreReleaseKeyword
    } else {
        stableKeyword || regex.matches(version)
    }
    return isStable.not()
}

// ===== ktlint =====
// download the shared .editorconfig (ktlint rules + IntelliJ code style) to the project root; one file covers every module
// delete .editorconfig to pick up a newer version from the server (./gradlew clean does not remove it)
tasks.register<de.undercouch.gradle.tasks.download.Download>("downloadEditorConfig") {
    download {
        onlyIf { !rootProject.file(".editorconfig").exists() }
        src("https://mobile-cdn.churchofjesuschrist.org/android/build/ktlint/v1/editorconfig-latest")
        dest(rootProject.file(".editorconfig"))
    }
}

// ./gradlew ktlintCheck or ./gradlew ktlintFormat (rules configured in .editorconfig)
allprojects {
    apply(plugin = rootProject.libs.plugins.ktlint.get().pluginId)

    configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        version.set(rootProject.libs.versions.ktlintEngine.get())
        filter {
            exclude { it.file.path.contains("${File.separator}build${File.separator}") }
        }
    }

    // ktlint (and Android Studio) only find .editorconfig in the project dir or its parents, so it is downloaded to the root (git ignored)
    tasks.withType<org.jlleitschuh.gradle.ktlint.tasks.BaseKtLintCheckTask>().configureEach {
        dependsOn(":downloadEditorConfig")
    }
    // ktlint 2.x depends on Guava (via the Kotlin Analysis API), which publishes both android and jre variants.
    // The ktlint-gradle plugin's configurations don't request a JVM environment, so Gradle can't choose; ask for the jre one.
    configurations.matching { it.name.startsWith("ktlint") }.configureEach {
        attributes {
            attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        }
    }
}

allprojects {
    apply(plugin = rootProject.libs.plugins.detekt.get().pluginId)
    apply(plugin = rootProject.libs.plugins.download.get().pluginId)

    // ===== Detekt =====
    // download detekt config file
    tasks.register<Download>("downloadDetektConfig") {
        download {
            onlyIf { !file("$projectDir/build/config/detektConfig.yml").exists() }
            src("https://mobile-cdn.churchofjesuschrist.org/android/build/detekt/v3/detektConfig-latest.yml")
            dest("$projectDir/build/config/detektConfig.yml")
        }
    }

    // ./gradlew detekt
    // ./gradlew detektDebug (support type checking)
    detekt {
        source.setFrom("src/main/kotlin", "src/commonMain/kotlin", "src/desktopMain/kotlin", "src/androidMain/kotlin")
        allRules = true // fail build on any finding
        buildUponDefaultConfig = true // preconfigure defaults
        config.setFrom(files("$projectDir/build/config/detektConfig.yml")) // point to your custom config defining rules to run, overwriting default behavior
        //    baseline = file("$projectDir/config/baseline.xml") // a way of suppressing issues before introducing detekt
    }

    tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
        dependsOn("downloadDetektConfig")

        // ignore ImageVector files
        exclude("**/ui/compose/icons/**")
        // KMP type-resolved tasks (detektMainAndroid, detektMainDesktop) also scan generated sources (KSP/Room/moko); skip them
        exclude { it.file.invariantSeparatorsPath.contains("/build/generated/") }

        reports {
            html.required.set(true) // observe findings in your browser with structure and code snippets
        }
    }
}

// ./gradlew detektAll — all non-test code in every module: plain detekt + type-resolved analysis.
// KMP modules (shared, composeApp) have no per-variant tasks (detektDebug, ...); theirs are per target compilation,
// so `./gradlew detektDebug` alone never analyzes them with type resolution. (iosMain is covered by plain detekt only.)
tasks.register("detektAll") {
    group = "verification"
    description = "Run detekt on all non-test code in every module (debug variant), with and without type resolution"
    allprojects.forEach { dependsOn(if (it == rootProject) ":detekt" else "${it.path}:detekt") }
    dependsOn(
        ":androidApp:detektDebug",
        ":shared:detektMainAndroid", // commonMain + androidMain
        ":shared:detektMainDesktop", // commonMain + desktopMain
        ":composeApp:detektMainAndroid",
        ":composeApp:detektMainDesktop"
    )
}

// ./gradlew checkAll — run before opening a PR / committing: detekt, ktlint, Android lint, and all unit tests (there is no CI).
// The KMP modules (shared, composeApp) have no Android lint task.
tasks.register("checkAll") {
    group = "verification"
    description = "Run detekt, ktlint, Android lint, and all unit tests (with Kover verification)"
    dependsOn(
        "detektAll",
        ":ktlintCheck", // root *.gradle.kts files
        ":shared:ktlintCheck",
        ":composeApp:ktlintCheck",
        ":androidApp:ktlintCheck",
        ":androidApp:lint", // AGP lints only the default (debug) variant
        ":androidApp:testDebugUnitTest",
        ":shared:koverVerify", // runs desktopTest
        ":composeApp:koverVerify" // runs desktopTest
    )
}
