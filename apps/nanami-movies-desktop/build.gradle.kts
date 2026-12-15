import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

val mobileMoviesVersionFallback = runCatching {
    val text = rootProject.file("apps/nanami-movies/build.gradle.kts").readText()
    Regex("""versionName\s*=\s*.*?"([0-9]+\.[0-9]+\.[0-9]+)"""").find(text)?.groupValues?.get(1)
}.getOrNull() ?: "1.1.0"

val appVersionName = providers.environmentVariable("NANAMI_MOVIES_DESKTOP_VERSION")
    .orElse(mobileMoviesVersionFallback)
    .get()

val appVersionCode = providers.environmentVariable("NANAMI_MOVIES_DESKTOP_VERSION_CODE")
    .orElse("1100")
    .get()
    .toLongOrNull() ?: 1100L

val simklClientId = providers.gradleProperty("SIMKL_MOVIES_CLIENT_ID")
    .orElse(providers.environmentVariable("SIMKL_MOVIES_CLIENT_ID"))
    .getOrElse("ac2e17ef7382fa9f3113b74345d22eadb36de496d3f2b5b52ebd1d030abce6fe")
    .filter { it.isLetterOrDigit() || it in "-_" }

val desktopPackageVersion = appVersionName
    .substringBefore('-')
    .split('.')
    .take(3)
    .let { parts ->
        val major = parts.getOrNull(0)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val minor = parts.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 1
        val patch = parts.getOrNull(2)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        "$major.$minor.$patch"
    }

// True 1:1 Single Source of Truth: compile Android's ACTUAL Compose Movies UI screens,
// theme, SIMKL sync, catalog, library, multi-episode resolver, and shared desktop engines!
val sharedMoviesCoreDir = layout.buildDirectory.dir("generated/sharedMoviesCore")
val syncSharedMoviesCore by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.dir("apps/manime/src/main/java")) {
        include(
            "io/maru/manime/HttpRequests.kt",
            "io/maru/manime/extensions/StremioAddonClient.kt",
            "io/maru/manime/torrent/StreamSafety.kt",
            "io/maru/manime/auth/NanamiTvQrAuth.kt"
        )
    }
    from(rootProject.layout.projectDirectory.dir("apps/nanami-movies/src/main/java")) {
        include(
            "io/maru/manime/extensions/SubtitleTrack.kt",
            "io/maru/movies/MovieLibrary.kt",
            "io/maru/movies/MoviesBrowse.kt",
            "io/maru/movies/MoviesCatalog.kt",
            "io/maru/movies/MoviesDetails.kt",
            "io/maru/movies/MoviesMultiEpisode.kt",
            "io/maru/movies/MoviesPreferences.kt",
            "io/maru/movies/MoviesReleaseNotes.kt",
            "io/maru/movies/MoviesRemoteNotice.kt",
            "io/maru/movies/MoviesSettings.kt",
            "io/maru/movies/MoviesSources.kt",
            "io/maru/movies/MoviesTheme.kt",
            "io/maru/movies/Simkl.kt"
        )
    }
    from(rootProject.layout.projectDirectory.dir("apps/manime-desktop/src/main/kotlin")) {
        include(
            "compat/AndroidAppCompat.kt",
            "compat/AndroidContentPmCompat.kt",
            "compat/AndroidManifestCompat.kt",
            "compat/AndroidNetCompat.kt",
            "compat/AndroidOsCompat.kt",
            "compat/AndroidTextFormatCompat.kt",
            "compat/AndroidViewCompat.kt",
            "compat/AndroidWidgetCompat.kt",
            "compat/AndroidXActivityCompat.kt",
            "compat/AndroidXCoreCompat.kt",
            "compat/ComposePlatformCompat.kt",
            "io/maru/manime/tv/AdaptiveDevice.kt",
            "io/maru/manime/cast/NanamiCastSubtitleHelper.kt",
            "io/maru/manime/player/DesktopPlayerTypes.kt",
            "io/maru/manime/desktop/engine/LibMpvPlayer.kt",
            "io/maru/manime/desktop/engine/DesktopGamepadInput.kt"
        )
    }
    into(sharedMoviesCoreDir)
}

val generatedBuildInfoDir = layout.buildDirectory.dir("generated/moviesDesktopBuildInfo")
val generateBuildInfo by tasks.registering {
    val outputDir = generatedBuildInfoDir
    val versionStr = appVersionName
    val codeVal = appVersionCode
    val simklId = simklClientId
    val channelStr = if (versionStr.contains("rotator", ignoreCase = true)) "rotator" else "stable"
    inputs.property("version", versionStr)
    inputs.property("code", codeVal)
    inputs.property("channel", channelStr)
    inputs.property("simklId", simklId)
    outputs.dir(outputDir)
    doLast {
        val moviesPkg = outputDir.get().asFile.resolve("io/maru/movies")
        moviesPkg.mkdirs()
        moviesPkg.resolve("BuildConfig.kt").writeText(
            """
            package io.maru.movies

            object BuildConfig {
                const val VERSION_NAME: String = "$versionStr"
                const val VERSION_CODE: Int = ${codeVal.toInt()}
                const val SIMKL_CLIENT_ID: String = "$simklId"
            }
            """.trimIndent() + "\n"
        )
        val deskPkg = outputDir.get().asFile.resolve("io/maru/movies/desktop")
        deskPkg.mkdirs()
        deskPkg.resolve("MoviesDesktopBuildInfo.kt").writeText(
            """
            package io.maru.movies.desktop

            internal object MoviesDesktopBuildInfo {
                const val VERSION_NAME: String = "$versionStr"
                const val VERSION_CODE: Long = ${codeVal}L
                const val CHANNEL: String = "$channelStr"
                const val REPO_SLUG: String = "JmDemisana/maru-multiplatform-projects"
            }
            """.trimIndent() + "\n"
        )
    }
}

kotlin {
    jvmToolchain(21)
    sourceSets {
        named("main") {
            kotlin.srcDir(sharedMoviesCoreDir)
            kotlin.srcDir(generatedBuildInfoDir)
        }
    }
}

tasks.named("compileKotlin") {
    dependsOn(syncSharedMoviesCore, generateBuildInfo)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")

    implementation("io.coil-kt.coil3:coil-compose:3.3.0") {
        exclude(group = "androidx.compose.runtime")
        exclude(group = "androidx.compose.foundation")
        exclude(group = "androidx.compose.ui")
        exclude(group = "androidx.lifecycle")
        exclude(group = "androidx.savedstate")
    }
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0") {
        exclude(group = "androidx.compose.runtime")
        exclude(group = "androidx.lifecycle")
    }

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
    implementation("com.google.zxing:core:3.5.3")

    val torrentVersion = "2.1.0-38"
    implementation("org.libtorrent4j:libtorrent4j:$torrentVersion")
    runtimeOnly("org.libtorrent4j:libtorrent4j-windows:$torrentVersion")

    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")

    testImplementation("junit:junit:4.13.2")
}

compose.desktop {
    application {
        mainClass = "io.maru.movies.desktop.MainKt"
        jvmArgs += listOf(
            "-Xmx1024m",
            "-Dsun.java2d.dpiaware=true"
        )

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "Nanami Movies"
            packageVersion = desktopPackageVersion
            vendor = "Maru"
            description = "Nanami Movies Desktop (Kotlin Multiplatform)"
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))

            includeAllModules = false
            modules(
                "java.desktop",
                "java.logging",
                "java.naming",
                "java.net.http",
                "java.sql",
                "jdk.crypto.ec",
                "jdk.httpserver",
                "jdk.unsupported"
            )

            windows {
                menu = true
                menuGroup = "Nanami Movies"
                shortcut = true
                perUserInstall = true
                upgradeUuid = "c3a91e74-6b20-4d88-a412-90e6f5c2b814"
                iconFile.set(project.file("src/main/resources/icon.ico"))
            }
        }
    }
}
