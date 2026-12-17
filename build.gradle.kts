import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.models.ProductRelease
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.5.0"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.zangles.sendero"
version = "0.13.2"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        // Use a local IDE when platformPath is set; otherwise download PhpStorm platformVersion.
        val platformPath = providers.gradleProperty("platformPath").orNull
        if (platformPath != null) {
            local(platformPath)
        } else {
            create("PS", providers.gradleProperty("platformVersion").get())
        }
        testFramework(TestFrameworkType.Platform)
    }

    // Bundled on purpose (the platform's copy is an internal module): request files are YAML.
    implementation("org.yaml:snakeyaml:2.7")

    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The 2026.3 platform runs on Java 25.
kotlin {
    jvmToolchain(25)
    compilerOptions {
        // Don't generate bridges for platform interface default methods
        // (Plugin Verifier reports them as deprecated/experimental API usages).
        jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)
    }
}

tasks.test {
    useJUnitPlatform()
}

intellijPlatform {
    instrumentCode = false
    buildSearchableOptions = false
    pluginVerification {
        ides {
            // -PverifyReleases: every released PhpStorm and IntelliJ IDEA since sinceBuild (downloads them).
            // Otherwise the local IDE when there is one, so no extra download is needed.
            val platformPath = providers.gradleProperty("platformPath").orNull
            when {
                providers.gradleProperty("verifyReleases").isPresent -> select {
                    types = listOf(IntelliJPlatformType.PhpStorm, IntelliJPlatformType.IntellijIdea)
                    channels = listOf(ProductRelease.Channel.RELEASE)
                    sinceBuild = "263"
                }
                platformPath != null -> local(file(platformPath))
                else -> recommended()
            }
        }
    }
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = provider { null }
        }
    }
}
