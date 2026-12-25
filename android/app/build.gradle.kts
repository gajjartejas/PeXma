import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

// The release key stays outside the project. Without it the release build works but is left unsigned.
val signingFile = file(providers.gradleProperty("expenses.signing").getOrElse("${System.getProperty("user.home")}/Documents/expenses-signing/keystore.properties"))

android {
    namespace = "com.gajjartejas.expenses"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.gajjartejas.expenses"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.5.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (signingFile.isFile) signingConfigs.create("release") {
        val signing = Properties().apply { signingFile.inputStream().use(::load) }
        storeFile = signingFile.resolveSibling(signing.getProperty("storeFile"))
        storePassword = signing.getProperty("storePassword")
        keyAlias = signing.getProperty("keyAlias")
        keyPassword = signing.getProperty("storePassword")
    }
    buildTypes {
        debug {
            // A second app with its own data, so testing never touches the real ledger on the same phone.
            applicationIdSuffix = ".debug"
        }
        release {
            // Drops the unused part of the Material icon library and other dead code.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

sqldelight {
    databases {
        create("LedgerDb") {
            packageName.set("com.gajjartejas.expenses.db")
        }
    }
}

/** Copies the canonical migrations from ../database into the app's assets, so the SQL files stay the single source of truth. */
abstract class CopyLedgerMigrations : DefaultTask() {
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile.resolve("migrations")
        out.deleteRecursively()
        out.mkdirs()
        sources.files.sortedBy { it.name }.forEach { it.copyTo(out.resolve(it.name), overwrite = true) }
    }
}

val migrationsDir = rootProject.file("../database")
val copyLedgerMigrations = tasks.register<CopyLedgerMigrations>("copyLedgerMigrations") {
    sources.from(fileTree(migrationsDir) { include("*.sql") })
    outputDir.set(layout.buildDirectory.dir("generated/ledgerAssets"))
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(copyLedgerMigrations, CopyLedgerMigrations::outputDir)
}

tasks.withType<Test>().configureEach {
    systemProperty("ledger.migrations.dir", migrationsDir.absolutePath)
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.navigation.suite)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.icons)
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.sqldelight.android)
    implementation(libs.sqlite.framework)
    implementation(libs.datastore.preferences)
    implementation(libs.work.runtime)
    implementation(libs.coil.compose)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.sqldelight.jvm)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.espresso)
}
