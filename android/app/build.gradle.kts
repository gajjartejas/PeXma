import com.android.build.api.variant.ApplicationAndroidComponentsExtension

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

android {
    namespace = "com.example.expenses"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.example.expenses"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        debug {
            // -PsideBySide installs a second app with its own data, for testing on a phone that holds a real ledger.
            if (providers.gradleProperty("sideBySide").isPresent) applicationIdSuffix = ".check"
        }
        release {
            // Drops the unused part of the Material icon library and other dead code.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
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
            packageName.set("com.example.expenses.db")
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
