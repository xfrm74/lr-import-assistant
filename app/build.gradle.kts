import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Identifikace buildu: v CI hash commitu z GitHubu, lokálně "local".
// Verze appky = <hlavní>.<číslo sestavení>, číslo sestavení je počet commitů (roste samo).
// Podle ní se jmenuje i soubor lria_<verze>.apk. Hlavní číslo se mění jen při větší změně.
val appMajor = "0.2"
val buildNumber = runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()
}.getOrDefault(0)
val appVersion = "$appMajor.$buildNumber"
val gitSha = (System.getenv("GITHUB_SHA") ?: "local").take(7)
val buildTime = OffsetDateTime.now(ZoneOffset.UTC)
    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'"))

android {
    namespace = "cz.soukr.lria"
    // Nové knihovny Compose vyžadují API 37.1 a víc (podverze se zadává přes release(...)).
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    // Jen kvůli vyhazování souborů z mezipaměti (src/main/jni); appka běží na jednom telefonu, stačí arm64.
    ndkVersion = "29.0.14206865"
    externalNativeBuild { ndkBuild { path = file("src/main/jni/Android.mk") } }

    defaultConfig {
        ndk { abiFilters += "arm64-v8a" }
        applicationId = "cz.soukr.lria"
        minSdk = 34
        targetSdk = 35
        versionCode = maxOf(buildNumber, 1)
        versionName = appVersion
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }

    // Stálý podpisový klíč pro release (aby šla appka aktualizovat přes sebe); mimo repo, hodnoty z prostředí / GitHub secrets.
    val keystorePath = System.getenv("LRIA_KEYSTORE")
    if (keystorePath != null) {
        signingConfigs.create("release") {
            storeFile = file(keystorePath)
            storePassword = System.getenv("LRIA_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("LRIA_KEY_ALIAS")
            keyPassword = System.getenv("LRIA_KEY_PASSWORD")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core")

    testImplementation("junit:junit:4.13.2")

    // Lint nástroj (androidLintTool) si drží starší knihovny s hlášenými zranitelnostmi; do APK se nedostanou,
    // ale vynucujeme opravené verze (stejné jako pro build classpath v kořenovém build.gradle.kts).
    constraints {
        listOf(
            "org.bouncycastle:bcprov-jdk18on:1.87",
            "org.bouncycastle:bcpkix-jdk18on:1.87",
            "com.google.guava:guava:33.8.0-jre",
            "org.apache.httpcomponents:httpclient:4.5.14",
            "org.apache.commons:commons-lang3:3.22.0",
            "org.jdom:jdom2:2.0.6.1",
            "org.bitbucket.b_c:jose4j:0.9.7",
        ).forEach { add("androidLintTool", it) }
    }
}

// Po sestavení ladicího APK vznikne kopie s čitelným názvem: app/build/outputs/lria/lria_<verze>.apk
val copyLriaApk = tasks.register<Copy>("copyLriaApk") {
    from(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
    into(layout.buildDirectory.dir("outputs/lria"))
    rename { "lria_$appVersion.apk" }
}
tasks.configureEach { if (name == "assembleDebug") finalizedBy(copyLriaApk) }

// Release APK (podepsaný stálým klíčem) pod stejným názvem; vzniká jen když je klíč k dispozici.
val copyLriaReleaseApk = tasks.register<Copy>("copyLriaReleaseApk") {
    from(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    into(layout.buildDirectory.dir("outputs/lria"))
    rename { "lria_$appVersion.apk" }
}
tasks.configureEach { if (name == "assembleRelease") finalizedBy(copyLriaReleaseApk) }
