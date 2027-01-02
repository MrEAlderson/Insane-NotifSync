import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import dev.rikka.tools.refine.RefineFactory
import java.util.Properties
import org.objectweb.asm.ClassVisitor

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    // Only puts Refine on the build classpath; its transform is registered below.
    alias(libs.plugins.refine) apply false
}

// The release workflow passes the release tag (see .github/workflows/build.yml). The update checker
// compares this version with the tag of the latest release.
val appVersion = providers.gradleProperty("appVersion").orNull?.removePrefix("v")?.ifBlank { null } ?: "1.2"

// 1.2.3 -> 10203
val appVersionCode = appVersion.substringBefore('-').split('.')
    .let { parts -> (0..2).fold(0) { code, i -> code * 100 + (parts.getOrNull(i)?.toIntOrNull() ?: 0) } }

android {
    namespace = "de.marcely.notifsyncer"
    // compileSdk only decides which APIs the build can see; device support comes from minSdk.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "de.marcely.notifsyncer"
        minSdk = 24
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The speech engine's native libraries are most of the APK, once per processor type. Only "arm"
    // is released: it runs on every phone and headunit. "x86" is for emulators on the developer's PC.
    flavorDimensions += "abi"
    productFlavors {
        create("arm") {
            dimension = "abi"
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
        create("x86") {
            dimension = "abi"
            ndk { abiFilters += "x86_64" }
        }
    }

    lint {
        // The build workflow runs it instead:
        // gradlew lintArmDebug
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
    }

    // Optional own signing key (keystore.properties is git-ignored); falls back to the default debug key.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val ownSigning = if (keystoreProps.getProperty("storePassword").isNullOrEmpty()) null else
        signingConfigs.create("own") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }

    buildTypes {
        debug {
            ownSigning?.let { signingConfig = it }
        }
        release {
            signingConfig = ownSigning ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    packaging {
        jniLibs {
            // Compressed, which more than halves the download: GitHub doesn't compress it, unlike
            // Google Play. Android unpacks the libraries when it installs the app.
            useLegacyPackaging = true
            excludes += "lib/x86/**"
            // Downloaded when it's needed, see OnnxRuntimeLibrary.
            excludes += "**/libonnxruntime.so"
        }
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    sourceSets {
        getByName("main") {
            resources.srcDir("src/main/resources")
        }
    }
}

// Rewrites the hidden-API stand-ins to the real framework classes. Applying the Refine plugin would
// run this over every library class too, and it looks up each class that any code mentions, which
// dominated full builds. So: only this module, and only lookups of stand-ins, whose @RefineAs
// classes must therefore have "Hidden" in their name.
abstract class StandInRefineFactory : RefineFactory(), AsmClassVisitorFactory<InstrumentationParameters> {
    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor {
        val standInsOnly = object : ClassContext by classContext {
            override fun loadClassData(className: String) =
                if ("Hidden" in className) classContext.loadClassData(className) else null
        }
        return super.createClassVisitor(standInsOnly, nextClassVisitor)
    }
}

androidComponents {
    onVariants { variant ->
        variant.components.forEach { component ->
            component.instrumentation.transformClassesWith(
                StandInRefineFactory::class.java, InstrumentationScope.PROJECT
            ) {}
        }
    }
}

dependencies {
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.collection)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.savedstate)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.androidx.security.crypto)
    implementation(libs.jmdns)
    implementation(libs.ktor.network)
    implementation(variantOf(libs.sherpa.onnx) { artifactType("aar") })
    implementation(libs.onnxruntime.android)
    // Experimental car media: MediaBrowserCompat, to browse and search media apps.
    implementation(libs.androidx.media)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    compileOnly(libs.libxposed.api)
    compileOnly(project(":hidden-api"))
    implementation(libs.refine.runtime)
}
