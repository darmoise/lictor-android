plugins {
    id("com.android.library") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    `maven-publish`
}

group = "com.github.darmoise"
version = System.getenv("VERSION") ?: "0.0.0-SNAPSHOT"

android {
    namespace = "com.github.darmoise.lictor"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        minSdk = 23
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    sourceSets {
        getByName("main").java.srcDir("src/main/kotlin")
        getByName("test").java.srcDir("src/test/kotlin")
        getByName("androidTest").java.srcDir("src/androidTest/kotlin")
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

kotlin {
    explicitApi()
    // The POM must depend on kotlin-stdlib 2.0.21, so that hosts on Kotlin 2.0 can use the library.
    coreLibrariesVersion = "2.0.21"
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
    }
}

dependencies {
    // The only runtime dependency is kotlin-stdlib, added by the Kotlin plugin.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

afterEvaluate {
    publishing {
        publications {
            register<MavenPublication>("release") {
                from(components["release"])
                groupId = "com.github.darmoise"
                artifactId = "lictor-android"
                version = project.version.toString()
                pom {
                    name.set("lictor-android")
                    description.set("Lightweight Android client library for the Lictor license server.")
                    url.set("https://github.com/darmoise/lictor-android")
                    licenses {
                        license {
                            name.set("MIT License")
                            url.set("https://opensource.org/licenses/MIT")
                        }
                    }
                    developers {
                        developer {
                            name.set("Lictor contributors")
                        }
                    }
                    scm {
                        url.set("https://github.com/darmoise/lictor-android")
                        connection.set("scm:git:https://github.com/darmoise/lictor-android.git")
                        developerConnection.set("scm:git:https://github.com/darmoise/lictor-android.git")
                    }
                }
            }
        }
    }
}
