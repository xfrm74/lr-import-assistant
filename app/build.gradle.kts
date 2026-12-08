import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Identifikace buildu: v CI hash commitu z GitHubu, lokálně "local".
val gitSha = (System.getenv("GITHUB_SHA") ?: "local").take(7)
val buildTime = OffsetDateTime.now(ZoneOffset.UTC)
    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'"))

android {
    namespace = "cz.soukr.lrrenamer"
    // Nové knihovny Compose vyžadují API 37.1 a víc (podverze se zadává přes release(...)).
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "cz.soukr.lrrenamer"
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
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
