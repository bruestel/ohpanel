import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * The build number (versionCode): the commits since a base commit, counted along this line -- so a build from a
 * newer commit is a newer one to Android and to the update's check, whatever other branches hold. The base is a commit
 * of main (0c2695c, 0.28.1: the last before the app). Where history is folded (commits squashed), the number would
 * drop: baseNumber raised by at least as much then, or no panel takes the next version. A
 * shallow clone or one without that commit cannot count it: an error, not a number that would make the next update
 * look older. Without git at all (a source archive): 1, with a warning.
 */
fun git(vararg args: String): String? = runCatching {
    val p = ProcessBuilder(listOf("git") + args).directory(rootDir).redirectErrorStream(true).start()
    val out = p.inputStream.bufferedReader().readText().trim()
    if (p.waitFor() == 0) out else null
}.getOrNull()

fun buildNumber(): Int {
    val base = "0c2695c603c9673250745332edbbdcb9afe294b3"
    val baseNumber = 310
    if (git("--version") == null) {
        logger.warn("OHpanel: no git, the build number is 1")
        return 1
    }
    if (git("rev-parse", "--is-shallow-repository") == "true")
        throw GradleException("OHpanel: a shallow clone, the build number cannot be counted (git fetch --unshallow)")
    if (git("merge-base", "--is-ancestor", base, "HEAD") == null)
        throw GradleException("OHpanel: commit $base is not in this history, the build number cannot be counted")
    val since = git("rev-list", "--count", "$base..HEAD")?.toIntOrNull()
        ?: throw GradleException("OHpanel: git rev-list failed, the build number cannot be counted")
    return baseNumber + since
}

/*
 * The version (versionName): the ESP32 firmware's, worked out as its CMakeLists.txt does (git describe, without the
 * tag's "v") -- one tag, one version for both: 0.29.0 from the tag v0.29.0, 0.28.1-65-gce6682c between two releases,
 * "-dirty" with uncommitted changes. Which of two builds is newer the build number above tells, not this.
 */
fun version(): String {
    git("update-index", "-q", "--refresh")   // a touched but unchanged file is no change
    return git("describe", "--tags", "--always", "--dirty")?.replace(Regex("^v(?=[0-9])"), "") ?: "0.0.0"
}

android {
    namespace = "net.bruestel.ohpanel"
    compileSdk = 37

    defaultConfig {
        applicationId = "net.bruestel.ohpanel"
        // The NSPanel Pro Gen2 runs Android 11, the first generation (NSPanel Pro, Pro 120) Android 8.1; neither gets another.
        minSdk = 27
        targetSdk = 30
        versionCode = buildNumber()
        versionName = version()
        // the panel's Android is 64 bit: the native libraries (TensorFlow Lite) for it only
        ndk { abiFilters += "arm64-v8a" }
    }

    // The release key lives in KeePassXC, not here: tools/release.sh takes it out for a build, into a directory in
    // memory, and hands it over in these variables. Without them a release build comes out unsigned.
    val releaseStore: String? = System.getenv("OHPANEL_RELEASE_STORE")
    signingConfigs {
        create("release") {
            if (releaseStore != null) {
                storeFile = file(releaseStore)
                storePassword = System.getenv("OHPANEL_RELEASE_PASSWORD")
                keyAlias = "ohpanel"
                keyPassword = System.getenv("OHPANEL_RELEASE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            // R8: what is not used goes, the rest gets short names (the rules keep what is reached by reflection)
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (releaseStore != null) signingConfigs.getByName("release") else null
        }
        // the release build signed with the debug key: to try R8's work on the panel over the debug app, which a
        // build with the release key cannot be installed over
        create("minified") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    lint {
        // Google Play's rule: OHpanel is installed on the panel, never from a store, and the panel stays on Android 11
        disable += "ExpiredTargetSdkVersion"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            // Netty and Bouncy Castle bring metadata of their own that clash in the APK
            excludes += setOf(
                /* Netty's native libraries are built for desktops and servers (Linux with
                   glibc, macOS, Windows): Android loads none of them, Netty then takes Java's
                   NIO transport (and HTTP/3 is not enabled). Their jars stay for the classes
                   Ktor refers to. */
                "META-INF/native/**",
                "META-INF/native-image/**",
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
            )
            // the same licence in each Bouncy Castle jar
            pickFirsts += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md", "META-INF/license/**")
        }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.json)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.jmdns)
    implementation(libs.paho.mqttv5)
    implementation(libs.okhttp)
    implementation(libs.lottie.compose)
    implementation(libs.zxing.core)
    // the video page: clips, a camera's RTSP and HLS
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.rtsp)
    implementation(libs.media3.okhttp)
    implementation(libs.okhttp.digest)   // a camera's Digest login over http
    // the panel config checked against docs/panel-config.schema.json, the one the ESP32 has too
    implementation(libs.jsonschema)
    // the wake word: microWakeWord's models (TensorFlow Lite)
    implementation(libs.litert)
    testImplementation(libs.junit)
}

/* The web interface (../web, Vue + Vite) is built with npm and goes into the
   APK's assets under www/, where the app's web server serves it from. */
abstract class BuildWeb : DefaultTask() {
    @get:InputFiles
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val webDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile.resolve("www")
        exec.exec {
            workingDir = webDir.get().asFile
            commandLine("npm", "install", "--no-audit", "--no-fund", "--loglevel=error")
        }
        exec.exec {
            workingDir = webDir.get().asFile
            commandLine("npm", "run", "build", "--", "--outDir", out.absolutePath, "--emptyOutDir")
        }
    }
}

val webSources = rootProject.layout.projectDirectory.dir("web")
val buildWeb = tasks.register<BuildWeb>("buildWeb") {
    webDir.set(webSources)
    sources.from(fileTree(webSources) { exclude("node_modules/**", "dist/**") })
    outputDir.set(layout.buildDirectory.dir("generated/web"))
}

/* The panel config's schema (docs/panel-config.schema.json, the one the ESP32's configuration follows too) goes into
   the APK's assets as it is: the panel checks a config against it (panel/ConfigSchema.kt). */
abstract class CopySchema : DefaultTask() {
    @get:InputFile
    abstract val schema: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        schema.get().asFile.copyTo(outputDir.get().asFile.resolve("panel-config.schema.json"), overwrite = true)
    }
}

val copySchema = tasks.register<CopySchema>("copySchema") {
    schema.set(rootProject.layout.projectDirectory.file("../docs/panel-config.schema.json"))
    outputDir.set(layout.buildDirectory.dir("generated/schema"))
}

/* The display design the panel's own screen draws with, from shared/ (one source for both panel families) and the ESP32's EU design (its manifest, its preview's layout):
   the fonts (Ubuntu, the Material Design Icons), the icon names, the languages' texts, openHAB's icons, the weather
   icons and their codes -- into the APK's assets under design/. The backgrounds at the panel's size are made by
   android/tools/backgrounds.py (in src/main/assets/design/backgrounds). */
abstract class CopyDesign : DefaultTask() {
    @get:Internal
    abstract val repo: DirectoryProperty

    @get:Input
    abstract val files: MapProperty<String, String>

    @get:InputFiles
    abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile.resolve("design")
        out.deleteRecursively()
        for ((from, to) in files.get()) {
            val src = repo.get().asFile.resolve(from)
            if (src.isDirectory) src.copyRecursively(out.resolve(to), overwrite = true)
            else src.copyTo(out.resolve(to), overwrite = true)
        }
    }
}

val designFiles = mapOf(
    "shared/design/fonts/Ubuntu-R.ttf" to "fonts/Ubuntu-R.ttf",
    "shared/design/fonts/materialdesignicons-webfont.ttf" to "fonts/mdi.ttf",
    "shared/design/icons.json" to "icons.json",
    "esp32/boards/nspanel/nextion/display-manifest-eu.json" to "manifest.json",
    "shared/design/weather-icons.json" to "weather-icons.json",
    "shared/design/weather" to "weather",
    "shared/design/weather-line-strong" to "weather-line-strong",
    "shared/texts/texts.json" to "texts.json",
    "shared/texts/openhab-icons.json" to "openhab-icons.json",
    // the ESP32's web page, whose panel editor and preview the NSPanel Pro's Panel page shows (one editor for both):
    // the page and the preview's layout (the EU design: the one the panel's screen draws); its icon set: IconSet
    "android/panel-editor/index.html" to "esp32/index.html",
    "esp32/www/layout-eu.json" to "esp32/layout.json",
    // lottie-web 5.13.0 (MIT, its light player): the preview's moving weather icon played by the browser
    "android/panel-editor/vendor/lottie_light.min.js" to "esp32/lottie.js",
    // their licences, in the APK beside them
    "shared/design/fonts/MDI-LICENSE.txt" to "licenses/MDI-LICENSE.txt",
    "shared/design/meteocons/LICENSE" to "licenses/METEOCONS-LICENSE.txt",
    "android/panel-editor/vendor/LOTTIE-WEB-LICENSE.txt" to "licenses/LOTTIE-WEB-LICENSE.txt",
)
/* The icon set the ESP32 page's preview and icon chooser draw with (GET /api/v1/assets): made as the firmware's build
   makes it (shared/design/icon_set.py, Python with Pillow and NumPy), into design/esp32/icon_set.bin. */
abstract class IconSet : DefaultTask() {
    @get:InputFiles
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val repo: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun make() {
        val out = outputDir.get().asFile.resolve("design/esp32/icon_set.bin")
        out.parentFile.mkdirs()
        exec.exec {
            workingDir = repo.get().asFile
            commandLine("python3", "shared/design/icon_set.py", "--image", out.absolutePath)
        }
    }
}
val iconSet = tasks.register<IconSet>("iconSet") {
    val root = rootProject.layout.projectDirectory.dir("..")
    repo.set(root)
    sources.from(root.file("shared/design/icon_set.py"), root.file("shared/design/icons.json"),
        root.file("shared/design/icon-meta.json"), root.file("shared/design/fonts/materialdesignicons-webfont.ttf"),
        root.file("shared/design/own_icons.py"))
    // the own icons' pictures too (own_icons.files(): what they are made from)
    sources.from(fileTree(root.dir("shared/design/icons")))
    outputDir.set(layout.buildDirectory.dir("generated/iconset"))
}
val copyDesign = tasks.register<CopyDesign>("copyDesign") {
    val root = rootProject.layout.projectDirectory.dir("..")
    repo.set(root)
    files.set(designFiles)
    sources.from(designFiles.keys.map { root.file(it) })
    outputDir.set(layout.buildDirectory.dir("generated/design"))
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(buildWeb, BuildWeb::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(copySchema, CopySchema::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(copyDesign, CopyDesign::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(iconSet, IconSet::outputDir)
}
