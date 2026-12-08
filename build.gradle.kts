// Knihovny uvnitř build nástrojů (Android Gradle Plugin, Gradle), které si nástroje drží ve starších verzích
// s hlášenými zranitelnostmi. Do APK se nedostanou (jsou jen v buildu), ale vynucujeme opravené verze,
// aby se sestavovalo se záplatovanými knihovnami a Dependabot nehlásil zbytečné alerty.
buildscript {
    dependencies {
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.87") { because("CVE v BouncyCastle < 1.85 (kritická)") }
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87") { because("CVE v BouncyCastle pkix < 1.84") }
            classpath("org.jdom:jdom2:2.0.6.1") { because("XXE v JDOM 2.0.6") }
            classpath("org.bitbucket.b_c:jose4j:0.9.7") { because("DoS přes komprimovaný JWE v jose4j < 0.9.6") }
            classpath("com.google.guava:guava:33.8.0-jre") { because("Guava 33.4.0 má hlášenou zranitelnost") }
            classpath("org.apache.httpcomponents:httpclient:4.5.14") { because("XSS v HttpClient < 4.5.13") }
            classpath("org.apache.commons:commons-lang3:3.22.0") { because("neomezená rekurze v commons-lang3 < 3.18") }
        }
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
