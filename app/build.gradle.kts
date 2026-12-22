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
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // One APK per processor family: the speech engine's native libraries are large, so a device
    // only gets its own. "arm" is for phones and headunits, "x86" for the emulator.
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
            ownSigning?.let { signingConfig = it }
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
            excludes += "lib/x86/**"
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
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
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
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
    compileOnly(libs.libxposed.api)
    compileOnly(project(":hidden-api"))
    implementation(libs.refine.runtime)
}
