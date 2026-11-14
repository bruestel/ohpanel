import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "net.bruestel.ohpanel"
    compileSdk = 37

    defaultConfig {
        applicationId = "net.bruestel.ohpanel"
        // The NSPanel Pro runs Android 11 and will not get another one.
        minSdk = 30
        targetSdk = 30
        // the build: the number of commits, so each build from a newer commit is a newer one to Android (and to the
        // update's check), the web interface showing it as "build N"
        versionCode = providers.exec {
            commandLine("git", "rev-list", "--count", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.map { it.trim().toIntOrNull() ?: 1 }.getOrElse(1)
        versionName = "0.1.0"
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

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(buildWeb, BuildWeb::outputDir)
}
