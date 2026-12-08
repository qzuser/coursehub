import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
}

group = "com.coursehub"
version = "0.12.0"

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.materialIconsExtended)
    implementation("io.github.moriafly:salt-ui:3.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    implementation("org.jsoup:jsoup:1.18.3")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

tasks.register<JavaExec>("dumpCards") {
    group = "verification"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.coursehub.backend.DumpCards")
    args(project.file("..").absolutePath)
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.register<JavaExec>("dumpPoint") {
    group = "verification"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.coursehub.backend.DumpPoint")
    args(project.file("..").absolutePath)
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.register<JavaExec>("apiServer") {
    group = "application"
    description = "Start CourseHub REST API (local HTTP)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.coursehub.backend.core.ApiMain")
    jvmArgs("-Dfile.encoding=UTF-8")
    args(project.file("..").absolutePath)
}

tasks.register<JavaExec>("distTest") {
    group = "verification"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.coursehub.backend.DistTest")
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.register<JavaExec>("backendCheck") {
    group = "verification"
    description = "Run Java backend self-check"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.coursehub.backend.BackendCheck")
    args(project.file("..").absolutePath)
    jvmArgs("-Dfile.encoding=UTF-8")
}

compose.desktop {
    application {
        mainClass = "com.coursehub.MainKt"
        jvmArgs += listOf("-Dfile.encoding=UTF-8", "-Dsun.java2d.uiScale.enabled=true",
            "-Dcoursehub.root=\$APPDIR")

        nativeDistributions {
            targetFormats(TargetFormat.Exe)
            packageName = "刷课中枢"
            packageVersion = "0.12.0"
            description = "Run CourseHub desktop app"
            vendor = "刷课中枢"
            modules("java.net.http", "java.naming", "java.management", "jdk.unsupported", "jdk.httpserver")
            windows {
                iconFile.set(project.file("app.ico"))
                menu = true
                shortcut = true
                dirChooser = true
                perUserInstall = true
            }
        }
    }
}



