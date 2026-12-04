import java.io.OutputStream
import java.util.Properties
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
}

// Folder whose photos are bundled into the app (copied into the TV's library on first run).
// Default: the project's photos/ folder. To use another folder, add to local.properties:
//   nerotv.photosDir=/path/to/your/photos
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val photosDir: String = localProps.getProperty("nerotv.photosDir")
    ?: rootProject.file("photos").absolutePath

/** Converts every photo (HEIC, JPG, PNG, …) to a JPEG no larger than 4K, using macOS `sips`. */
abstract class ConvertPhotos @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {
    @get:InputDirectory
    abstract val source: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun run() {
        val out = output.get().asFile.resolve("photos")
        out.deleteRecursively()
        out.mkdirs()
        val exts = setOf("jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "bmp", "tif", "tiff")
        val files = source.get().asFile.listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in exts }
            .sortedBy { it.name.lowercase() }
        if (files.isEmpty()) {
            logger.lifecycle("No photos in ${source.get().asFile}: the app starts empty (add photos from a phone)")
            return
        }
        files.forEachIndexed { i, f ->
            val target = File(out, "%03d_%s.jpg".format(i, f.nameWithoutExtension))
            execOps.exec {
                commandLine("sips", "-s", "format", "jpeg", "-s", "formatOptions", "90",
                    "-Z", "3840", f.absolutePath, "--out", target.absolutePath)
                standardOutput = OutputStream.nullOutputStream()
            }
        }
        logger.lifecycle("Bundled ${files.size} photos from ${source.get().asFile}")
    }
}

val convertPhotos = tasks.register<ConvertPhotos>("convertPhotos") {
    source.set(file(photosDir))
}

android {
    namespace = "com.nerotv.slideshow"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nerotv.slideshow"
        minSdk = 24
        targetSdk = 36
        versionCode = 3
        versionName = "1.2"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    // Three builds, all with the same app id so each installs as an update over the others:
    //   tvOnline       – Android TV: remote control, TV wording
    //   tabletOnline   – tablet: touch gestures, tablet wording, can be the home app
    //   tabletOffline  – tablet + offline mode (VPN that blocks internet, keeps the home network)
    flavorDimensions += listOf("device", "network")
    productFlavors {
        create("tv") {
            dimension = "device"
            buildConfigField("boolean", "TABLET", "false")
        }
        create("tablet") {
            dimension = "device"
            buildConfigField("boolean", "TABLET", "true")
        }
        create("online") {
            dimension = "network"
        }
        create("offline") {
            dimension = "network"
        }
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3") // QR code generation
}

androidComponents {
    // Offline mode is only for tablets.
    beforeVariants { variant ->
        if (variant.productFlavors.containsAll(listOf("device" to "tv", "network" to "offline"))) {
            variant.enable = false
        }
    }
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(convertPhotos, ConvertPhotos::output)
    }
}
