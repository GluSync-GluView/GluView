import java.time.Instant

// App GluView do relógio Wear OS (plano Projeto DM1/GluView/14_wearos_plano_execucao_emulador.md,
// Fases 5-7). MESMO applicationId do celular (com.gluview.app) e mesma chave de assinatura: o Data
// Layer só entrega dados entre apps com mesmo pacote e mesma assinatura. Recebe a leitura do celular
// e mostra em complication, tile e numa tela própria; sem o celular, busca no GluSync (plano B).
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// versionName do celular (fonte única): o relógio sai sempre com a mesma versão.
val appVersionName: String = Regex("""\?: "(\d+\.\d+\.\d+)"""")
    .find(rootProject.file("app/build.gradle.kts").readText())?.groupValues?.get(1) ?: "0.0.0"

// Mesma regra do :app: versionCode = minutos desde 2026-01-01 UTC só quando gera APK.
val wearVersionCode: Int = (findProperty("gluview.versionCode") as String?)?.toInt() ?: run {
    val buildsApk = gradle.startParameter.taskNames.any {
        it.contains("assemble", ignoreCase = true) || it.contains("install", ignoreCase = true) ||
            it.contains("bundle", ignoreCase = true)
    }
    if (buildsApk) {
        val epoch = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        ((System.currentTimeMillis() - epoch) / 60_000L).toInt()
    } else 1
}

android {
    namespace  = "com.gluview.wear"
    // 36: exigido pela biblioteca Watch Face Push (plano 16). minSdk continua 30: o Push é opcional em runtime.
    compileSdk = 36

    defaultConfig {
        applicationId = "com.gluview.app"
        // Mesmo sufixo opcional do :app (-Pgluview.applicationIdSuffix=...), para o par de teste conversar.
        (findProperty("gluview.applicationIdSuffix") as String?)?.let { applicationIdSuffix = it }
        minSdk        = 30   // Wear OS 3 (Galaxy Watch 4 em diante)
        targetSdk     = 35
        versionCode   = wearVersionCode
        // Mesma versão do celular: lida do app/build.gradle.kts (fonte única, a que o publish-release lê).
        versionName   = (findProperty("gluview.versionName") as String?) ?: appVersionName
        // Ferramentas de teste (receiver de depuração p/ apontar o plano B a um GluSync local).
        buildConfigField("boolean", "DEBUG_TOOLS", "false")
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DEBUG_TOOLS", "true")
        }
        release {
            // Build reproduzível (docs/verify-apk.md): este arquivo muda conforme a pasta .git de quem
            // compila (clone, worktree, zip). O commit publicado está no manifest.json da Release.
            vcsInfo { include = false }
            // R8 ligado (Fase 10): sem ele o APK do relógio passava de 26 MB, e relógio tem pouco espaço.
            // Componentes do manifesto, Workers e Tink já trazem as regras de keep das próprias libs.
            isMinifyEnabled   = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Par do build "demo" do :app (com.gluview.app.demo): mesmo sufixo, senão o Data Layer não
        // liga os dois. Usado para testar no emulador com a glicemia sintética do modo demonstração.
        create("demo") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".demo"
            versionNameSuffix   = "-demo"
            matchingFallbacks  += listOf("debug")
        }
    }

    // Auditoria 28: mesmo portão do :app (ver app/build.gradle.kts).
    lint {
        baseline = file("lint-baseline.xml")
        abortOnError = true
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable",
            "UseTomlInstead", "OldTargetApi", "MissingQuantity")
        error += setOf("MissingTranslation", "ExtraTranslation", "StringFormatInvalid",
            "StringFormatMatches", "StringFormatCount", "Typos", "DefaultLocale")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildFeatures {
        compose     = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":wear-contract"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.wear.compose.material)
    implementation(libs.wear.compose.foundation)

    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(libs.wear.complications.data.source.ktx)
    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.protolayout.material)
    implementation(libs.wear.protolayout.expression)
    implementation(libs.androidx.concurrent.futures.ktx)
    // Plano 16 (W3): instalar o visor desenhado pelo usuário (Wear OS 6+; opcional em runtime).
    implementation(libs.wear.watchfacepush)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.security.crypto)

    testImplementation("junit:junit:4.13.2")
    // Versões corrigidas de bibliotecas que vêm de carona em outras (avisos GHSA-xxph-c9ww-hj94 e
    // GHSA-735f-pc8j-v9w8). Dá para tirar quando as que as trazem subirem para estas ou mais novas.
    constraints {
        implementation("com.google.guava:guava:33.7.2-android")
        implementation("com.google.protobuf:protobuf-java:3.25.5")
    }
    testImplementation("org.json:json:20260719") // org.json real nos testes JVM (o android.jar só tem stubs)
    testImplementation(libs.robolectric)         // o que o relógio guarda e apaga na troca de conta
}
