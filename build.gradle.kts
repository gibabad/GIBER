// Top-level build file where you can add configuration options common to all sub-projects/modules.

// GIBER_TOOLCHAIN_092A
// Local build-tool dependencies only; reassess when stable AGP updates them.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.google.guava:guava:33.7.2-jre")
        classpath("org.apache.commons:commons-lang3:3.18.0")
        classpath("org.bitbucket.b_c:jose4j:0.9.6")
        classpath("org.bouncycastle:bcpkix-jdk18on:1.87")
        classpath("org.bouncycastle:bcprov-jdk18on:1.87")
        classpath("org.bouncycastle:bcutil-jdk18on:1.87")
        classpath("org.jdom:jdom2:2.0.6.1")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
}