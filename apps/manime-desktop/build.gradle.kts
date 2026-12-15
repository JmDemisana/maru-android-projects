import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

val unifiedReleaseNumber = runCatching {
    rootProject.file("NANAMI_RELEASE").readText().trim().toIntOrNull()
}.getOrNull() ?: 20

val appVersionName = providers.environmentVariable("NANAMI_ANIME_DESKTOP_VERSION")
    .orElse(unifiedReleaseNumber.toString())
    .get()

val appVersionCode = providers.environmentVariable("NANAMI_ANIME_DESKTOP_VERSION_CODE")
    .orElse((unifiedReleaseNumber * 1000 + 999).toString())
    .get()
    .toLongOrNull() ?: (unifiedReleaseNumber * 1000L + 999L)

val desktopPackageVersion = appVersionName
    .substringBefore('-')
    .split('.')
    .take(3)
    .let { parts ->
        val major = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(1, 255) ?: unifiedReleaseNumber.coerceIn(1, 255)
        val minor = parts.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val patch = parts.getOrNull(2)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        "$major.$minor.$patch"
    }

// True 1:1 Single Source of Truth: compile Android's ACTUAL Compose UI screens,
// theme, local library, offline vault, resolvers, and player chrome directly on Desktop!
val sharedAnimeCoreDir = layout.buildDirectory.dir("generated/sharedAnimeCore")
val syncSharedAnimeCore by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.dir("apps/manime/src/main/java")) {
        include(
            "io/maru/manime/AniListClient.kt",
            "io/maru/manime/HttpRequests.kt",
            "io/maru/manime/KnownDubRegistry.kt",
            "io/maru/manime/LocalLibraryStore.kt",
            "io/maru/manime/MaruTheme.kt",
            "io/maru/manime/PlaybackPolicy.kt",
            "io/maru/manime/ReleaseNotes.kt",
            "io/maru/manime/RemoteNoticeManager.kt",
            "io/maru/manime/auth/NanamiTvQrAuth.kt",
            "io/maru/manime/extensions/AdultStreamFallback.kt",
            "io/maru/manime/extensions/AniScheduleRepository.kt",
            "io/maru/manime/extensions/CrunchyrollStreamEngine.kt",
            "io/maru/manime/extensions/ExtensionSource.kt",
            "io/maru/manime/extensions/FallbackStreamResolvers.kt",
            "io/maru/manime/extensions/HstreamResolver.kt",
            "io/maru/manime/extensions/PlaybackSourcePreference.kt",
            "io/maru/manime/extensions/SourceTitleSearch.kt",
            "io/maru/manime/extensions/StremioAddonClient.kt",
            "io/maru/manime/torrent/OfflineVault.kt",
            "io/maru/manime/torrent/StreamSafety.kt",
            "io/maru/manime/screens/AniListMarkdown.kt",
            "io/maru/manime/screens/AniListSocialScreen.kt",
            "io/maru/manime/screens/AnimeDetailScreen.kt",
            "io/maru/manime/screens/DashboardScreen.kt",
            "io/maru/manime/screens/ProfileScreen.kt",
            "io/maru/manime/screens/SearchScreen.kt",
            "io/maru/manime/screens/SettingsScreen.kt",
            "io/maru/manime/screens/UserProfileScreen.kt",
            "io/maru/manime/player/AnimeWatchInfoSheet.kt",
            "io/maru/manime/player/PlayerChrome.kt",
            "io/maru/manime/player/SnippetClipOverlay.kt"
        )
    }
    into(sharedAnimeCoreDir)
}

val generatedBuildInfoDir = layout.buildDirectory.dir("generated/desktopBuildInfo")
val generateBuildInfo by tasks.registering {
    val outputDir = generatedBuildInfoDir
    val versionStr = appVersionName
    val codeVal = appVersionCode
    val channelStr = if (versionStr.contains("rotator", ignoreCase = true)) "rotator" else "stable"
    inputs.property("version", versionStr)
    inputs.property("code", codeVal)
    inputs.property("channel", channelStr)
    outputs.dir(outputDir)
    doLast {
        val pkgDir = outputDir.get().asFile.resolve("io/maru/manime/desktop")
        pkgDir.mkdirs()
        pkgDir.resolve("DesktopBuildInfo.kt").writeText(
            """
            package io.maru.manime.desktop

            internal object DesktopBuildInfo {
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
            kotlin.srcDir(sharedAnimeCoreDir)
            kotlin.srcDir(generatedBuildInfoDir)
        }
    }
}

tasks.named("compileKotlin") {
    dependsOn(syncSharedAnimeCore, generateBuildInfo)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")

    // Coil 3 (backing the Android Coil 2 compat layer seamlessly).
    // Exclude duplicate AndroidX Compose/Lifecycle/SavedState artifacts so JetBrains Compose Desktop
    // owns a single coherent runtime classpath (prevents split 1.9.3 vs 1.9.4 crashes!).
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

    // Shared JVM networking, parsing, and QR code libs matching Android
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.1")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.json:json:20240303")
    implementation("com.google.zxing:core:3.5.3")

    // Exact same libtorrent4j version as Android (:apps:manime)
    val torrentVersion = "2.1.0-38"
    implementation("org.libtorrent4j:libtorrent4j:$torrentVersion")
    runtimeOnly("org.libtorrent4j:libtorrent4j-windows:$torrentVersion")

    // Native bindings for libmpv-2.dll + Windows media keys & volume rocker
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")

    testImplementation("junit:junit:4.13.2")
}

compose.desktop {
    application {
        mainClass = "io.maru.manime.desktop.MainKt"
        jvmArgs += listOf(
            "-Xmx1024m",
            "-Dsun.java2d.dpiaware=true"
        )

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "Nanami Anime"
            packageVersion = desktopPackageVersion
            vendor = "Maru"
            description = "Nanami Anime Desktop (Kotlin Multiplatform)"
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
                menuGroup = "Nanami Anime"
                shortcut = true
                perUserInstall = true
                upgradeUuid = "e8d44f92-21b0-4f7c-9e4b-1b7d8e6f3a21"
                iconFile.set(project.file("src/main/resources/icon.ico"))
            }
        }
    }
}
