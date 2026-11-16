import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * The build number (versionCode): the commits since the one that brought it in (1cc92c0, build 176), counted
 * along this line -- so a build from a newer commit is a newer one to Android and to the update's check, whatever
 * other branches hold. A shallow clone or one without that commit cannot count it: an error, not a number that
 * would make the next update look older. Without git at all (a source archive): 1, with a warning.
 */
fun buildNumber(): Int {
    val base = "1cc92c0271954b4c59773225b13863ee7a3951e0"
    val baseNumber = 176
    fun git(vararg args: String): String? = runCatching {
        val p = ProcessBuilder(listOf("git") + args).directory(rootDir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() == 0) out else null
    }.getOrNull()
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

android {
    namespace = "net.bruestel.ohpanel"
    compileSdk = 37

    defaultConfig {
        applicationId = "net.bruestel.ohpanel"
        // The NSPanel Pro runs Android 11 and will not get another one.
        minSdk = 30
        targetSdk = 30
        versionCode = buildNumber()
        versionName = "0.1.0"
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
    schema.set(rootProject.layout.projectDirectory.file("../../docs/panel-config.schema.json"))
    outputDir.set(layout.buildDirectory.dir("generated/schema"))
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(buildWeb, BuildWeb::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(copySchema, CopySchema::outputDir)
}
