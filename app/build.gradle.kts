import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** Wartości spoza repozytorium: dane podpisu wydania i adres kodu. */
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

fun local(name: String): String? =
    (project.findProperty(name) as String?) ?: localProperties.getProperty(name)

// Adres kodu źródłowego pokazywany w aplikacji — GPL wymaga, żeby użytkownik
// wiedział, skąd go wziąć. Fork ustawia własny: -PsourceUrl=...
val sourceUrl: String = local("sourceUrl")
    ?: "https://github.com/arma-technology/arma-files"

// Serwer zgłoszeń z karty „O aplikacji” (feedback-server/, wdrożony w wersji
// PHP na arma-technology.pl). Fork ustawia własny albo pusty (-PfeedbackUrl=):
// pusty = formularz otwiera gotowe zgłoszenie na GitHubie.
val feedbackUrl: String = local("feedbackUrl") ?: "https://arma-technology.pl/zgloszenia/"

// Link „Postaw nam kawę” w „O aplikacji” i menu ⋮. Pusty = ukryty, np. dla
// wersji w Google Play, która nie pozwala kierować do płatności spoza sklepu:
// -PdonateUrl=
val donateUrl: String = local("donateUrl") ?: "https://ko-fi.com/armatechnology"

android {
    namespace = "pl.arma.files"
    compileSdk = 36
    // Ta sama wersja co w :dwg i :libarchive — bez niej AGP nie znajdował
    // narzędzia do odchudzania bibliotek i pakował je z informacjami debugowania.
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "pl.arma.files"
        minSdk = 26
        targetSdk = 36
        versionCode = 30
        versionName = "0.13.1"

        buildConfigField("String", "SOURCE_URL", "\"$sourceUrl\"")
        buildConfigField("String", "FEEDBACK_URL", "\"$feedbackUrl\"")
        buildConfigField("String", "DONATE_URL", "\"$donateUrl\"")
    }

    signingConfigs {
        create("release") {
            // Klucz i hasła są poza repozytorium — patrz local.properties oraz
            // katalog ArmaFiles-klucz. Bez nich wydanie buduje się niepodpisane.
            local("storeFile")?.let { path ->
                storeFile = file(path)
                storePassword = local("storePassword")
                keyAlias = local("keyAlias")
                keyPassword = local("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Pozwala zainstalować zminifikowane wydanie obok już zainstalowanej
            // aplikacji, żeby je sprawdzić bez kasowania jej danych:
            // ./gradlew assembleRelease -PreleaseIdSuffix=.test
            local("releaseIdSuffix")?.let { applicationIdSuffix = it }
            // Druga ikona na telefonie musi się różnić od pierwszej.
            manifestPlaceholders["appLabel"] = local("releaseLabel") ?: "ARMA Files"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // F-Droid wycina blok signingConfigs i podpisuje sam — wtedy
            // konfiguracji „release” nie ma, a wydanie zostaje niepodpisane.
            signingConfig = signingConfigs.findByName("release")?.takeIf { it.storeFile != null }
        }
        debug {
            // Wersja robocza obok wydania na tym samym telefonie — inaczej
            // instalacja jednej nadpisywałaby drugą i gubiła jej dane.
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appLabel"] = "ARMA Files debug"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Tablice kryptografii postkwantowej BouncyCastle to zasoby w archiwum,
        // a nie klasy, więc R8 ich nie usuwa mimo że nigdy z nich nie korzystamy.
        // Same pliki „picnic" to ponad megabajt.
        resources.excludes += "org/bouncycastle/pqc/**"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":viewer"))
    implementation(project(":dwg"))
    implementation(project(":libarchive"))
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("io.coil-kt.coil3:coil-compose:3.2.0")
    implementation("io.coil-kt.coil3:coil-svg:3.2.0")
    // Odtwarzanie muzyki w szybkim podglądzie.
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("commons-net:commons-net:3.13.0")
    // 2.1.10, bo 2.1.9 potrzebowal bcprov-jdk15on, a z nowszym bcprov-jdk18on
    // (od sshj) brakowalo mu DERApplicationSpecific i SMB nie laczyl sie wcale.
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")
    implementation("com.hierynomus:sshj:0.38.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.slf4j:slf4j-api:2.0.17")
    implementation("org.slf4j:slf4j-nop:2.0.17")
    // Archiwa: tar, 7z, ar, cpio, arj i kompresory (gz, bz2, xz, lzma, zstd,
    // lz4, brotli, snappy, Z). ZIP przez zip4j, bo ten czyta też szyfrowane
    // (ZipCrypto i AES) i potrafi je tworzyć.
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.10")
    implementation("org.brotli:dec:0.1.2")
    implementation("com.github.luben:zstd-jni:1.5.7-4@aar")
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    // Okresowa synchronizacja kopii offline w tle.
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    // Robolectric, bo silnik operacji posługuje się android.net.Uri, które poza
    // emulatorem rzuca "not mocked". Sama logika konfliktów i kosza jest czysta.
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}

// Profil startowy ART (assets/dexopt/baseline.prof) wychodzi z AGP raz tak, raz
// inaczej przy tym samym kodzie, a F-Droid porównuje APK bajt w bajt z naszym
// podpisanym wydaniem. Bez profilu aplikacja działa tak samo, tylko pierwszy
// start po instalacji jest odrobinę wolniejszy.
tasks.matching { it.name.contains("ArtProfile") }.configureEach { enabled = false }
