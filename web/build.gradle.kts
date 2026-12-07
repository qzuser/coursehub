plugins {
    java
    application
}

group = "com.coursehub"
version = "1.0.0"

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
}

dependencies {
    implementation("org.jsoup:jsoup:1.18.3")
    testImplementation("junit:junit:4.13.2")
}

sourceSets {
    main {
        java {
            // 完全分离：Java 后端源码已复制到本工程 src/main/java，不再引用 desktop 目录
            srcDir("src/main/java")
        }
        resources {
            srcDirs("src/main/resources")
        }
    }
}

application {
    mainClass.set("com.coursehub.web.WebServer")
}

tasks.named<ProcessResources>("processResources") {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.withType<JavaExec> {
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.register<JavaExec>("runWeb") {
    group = "application"
    description = "启动 CourseHub Web 服务"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.coursehub.web.WebServer")
    jvmArgs("-Dfile.encoding=UTF-8")
    // 数据根=web 项目自身目录（便携版解压即用，profiles 自动建在本目录）
    args(project.projectDir.absolutePath, "8090")
}
