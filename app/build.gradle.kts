import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Версия - только в version.properties в корне репозитория.
val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

// Отдельные папки сборки, чтобы несколько сборок из одной рабочей папки не мешали друг другу:
// ./gradlew -Pkeytnos.build=<имя> --project-cache-dir .gradle-<имя> :app:assembleDebug
// Выход - app/build-<имя>/, CMake - app/.cxx-<имя>/. Без свойства - обычные app/build/ и app/.cxx/.
val buildName: String? = providers.gradleProperty("keytnos.build").orNull
if (buildName != null) {
    layout.buildDirectory.set(layout.projectDirectory.dir("build-$buildName"))
}

// Подпись своим ключом Keytnos - и отладочная, и выпускная сборка. Ключ и пароли лежат вне репозитория:
// ../Keytnos_secrets/keystore.properties рядом с ним (или путь в -Pkeytnos.signing=...). Нет файла (чужой клон) -
// отладочная подпись Android по умолчанию, выпускная сборка без подписи.
val signingFile: File = providers.gradleProperty("keytnos.signing").orNull?.let { file(it) }
    ?: rootProject.file("../Keytnos_secrets/keystore.properties")
val signingProps: Properties? = if (signingFile.isFile) {
    Properties().apply { signingFile.inputStream().use { load(it) } }
} else {
    null
}

android {
    namespace = "net.sit30.keytnos"
    compileSdk = 36
    ndkVersion = "29.0.13113456"

    defaultConfig {
        // ID приложения и пакет кода (namespace) - net.sit30.keytnos, как у iOS
        applicationId = "net.sit30.keytnos"
        minSdk = 26
        targetSdk = 36
        versionCode = versionProps.getProperty("versionCode").toInt()
        versionName = versionProps.getProperty("versionName")
        ndk {
            // Телефоны и эмулятор на Apple Silicon - arm64; ExecuTorch и tinyasr собираются под неё.
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
            if (buildName != null) {
                buildStagingDirectory = file(".cxx-$buildName")
            }
        }
    }

    signingConfigs {
        if (signingProps != null) {
            create("keytnos") {
                storeFile = File(signingFile.parentFile, signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("keytnos")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("keytnos")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // Словари и модель открываются прямо из APK (mmap), поэтому без сжатия.
        noCompress += listOf("trie", "pte")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Ассеты свайпа (без сжатия, androidResources выше): словари ru_aosp.trie и en_aosp.trie собирает
// tools/build_dictionary.py из списков слов AOSP (ThirdParty/AOSPDictionary, около 4 с на словарь, в git их нет),
// модель honorable_sturgeon.pte и .json копируется из ThirdParty/FutoSwipeModel. Задача <вариант>SwipeAssets.
abstract class SwipeAssetsTask : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val script: RegularFileProperty

    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val russianWords: RegularFileProperty

    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val englishWords: RegularFileProperty

    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val model: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:javax.inject.Inject
    abstract val exec: org.gradle.process.ExecOperations

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        for ((name, words, alphabet) in listOf(Triple("ru_aosp", russianWords, "ru"), Triple("en_aosp", englishWords, "en"))) {
            exec.exec {
                commandLine("python3", script.get().asFile, words.get().asFile, File(out, "$name.trie"), "--alphabet", alphabet)
            }
        }
        model.forEach { it.copyTo(File(out, it.name)) }
    }
}

androidComponents {
    onVariants { variant ->
        val swipeAssets = tasks.register<SwipeAssetsTask>("${variant.name}SwipeAssets") {
            script.set(rootProject.file("tools/build_dictionary.py"))
            russianWords.set(rootProject.file("ThirdParty/AOSPDictionary/ru_wordlist.combined.gz"))
            englishWords.set(rootProject.file("ThirdParty/AOSPDictionary/en_US_wordlist.combined.gz"))
            model.from(
                rootProject.file("ThirdParty/FutoSwipeModel/honorable_sturgeon.pte"),
                rootProject.file("ThirdParty/FutoSwipeModel/honorable_sturgeon.json"),
            )
        }
        variant.sources.assets?.addGeneratedSourceDirectory(swipeAssets, SwipeAssetsTask::outputDir)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.recyclerview)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.autofill)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}
