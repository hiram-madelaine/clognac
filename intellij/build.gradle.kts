plugins {
    java
    id("dev.clojurephant.clojure") version "0.7.0"
    id("org.jetbrains.intellij") version "1.17.4"
    // not applied: brings the Kotlin 1.9 the line above needs and Gradle 7 lacks
    id("org.jetbrains.kotlin.jvm") version "1.9.10" apply false
}

group = "io.github.hiram-madelaine"
version = "0.1.0"

repositories {
    mavenCentral()
    maven {
        name = "Clojars"
        url = uri("https://repo.clojars.org")
    }
}

dependencies {
    implementation("org.clojure:clojure:1.12.0")
    implementation("rewrite-clj:rewrite-clj:1.2.50")
    implementation("com.github.ericdallo:clj4intellij:0.9.0") {
        exclude(group = "nrepl")
    }
}

// Compiled against the oldest IDE supported, run on the later ones: this
// Gradle plugin, the 1.x, cannot compile against 2024.2 and later.
intellij {
    pluginName.set("clognac")
    type.set("IC")
    version.set("2023.3")
    updateSinceUntilBuild.set(false)
    instrumentCode.set(false)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks {
    // asks GitHub for a newer version of the Gradle plugin, without a timeout:
    // the build hangs when GitHub does
    initializeIntelliJPlugin {
        selfUpdateCheck.set(false)
    }
    patchPluginXml {
        sinceBuild.set("233")
    }
    buildSearchableOptions {
        enabled = false
    }
}

clojure.builds.named("main") {
    sourceRoots.from("../src")
    classpath.from(sourceSets.main.get().runtimeClasspath.asPath)
    checkAll()
    aotAll()
    reflection.set("fail")
}
