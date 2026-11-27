plugins { java }

group = "net.cnkd.titles"
version = "1.0.0"

val apiJar = file(providers.gradleProperty("cnkdPluginApiJar")
    .orElse("libs/server-plugin-api-1.3.0.jar").get())

if (!apiJar.isFile) throw GradleException("Plugin API 1.3.0 is missing: $apiJar")

tasks.jar {
    archiveFileName.set("cnkd-next-single-room-titles-1.0.0.jar")
}

dependencies {
    compileOnly(files(apiJar))
    testImplementation(files(apiJar))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(11)
    options.encoding = "UTF-8"
}

tasks.register<JavaExec>("verifyTitleStore") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("net.cnkd.titles.TitleStoreTest")
}

tasks.check { dependsOn("verifyTitleStore") }
tasks.test { enabled = false } // The dependency-free rule fixture runs as an explicit JavaExec gate.
