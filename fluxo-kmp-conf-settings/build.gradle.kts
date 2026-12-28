import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApis

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.build.config)
    alias(libs.plugins.vanniktech.mvn.publish)
    // Task type only, for `checkForbiddenGradleApi`.
    alias(libs.plugins.forbiddenapis) apply false
}

group = "io.github.fluxo-kt"
version = libs.versions.version.get()
description = "Settings part of FluxoKMPConf: puts the Gradle plugins FluxoKMPConf applies by id " +
    "(KSP, plugin-publish, dependency analysis) on each project's build classpath."

val mainPluginId = libs.plugins.fluxo.conf.get().pluginId

fkcSetupGradlePlugin(
    pluginId = "$mainPluginId.settings",
    pluginName = "fluxo-kmp-conf-settings",
    pluginClass = "fluxo.settings.FluxoKmpConfSettingsPlugin",
    displayName = "FluxoKMPConf (settings)",
    tags = listOf("kotlin", "kotlin-multiplatform", "gradle-configuration"),
    // Compiled into the main plugin too: its root-only fallback runs the same injector.
    kotlin = { sourceSets.main { kotlin.srcDir("src/shared/kotlin") } },
) {
    githubProject = "fluxo-kt/fluxo-kmp-conf"
    enablePublication = true
    setupVerification = true
    enableApiValidation = true
    setupCoroutines = false
    publicationConfig {
        developerId = "amal"
        developerName = "Art Shendrik"
        developerEmail = "artyom.shendrik@gmail.com"
    }
}


// The main plugin's compatibility suite resolves both plugins from one local repository.
plugins.withId("maven-publish") {
    extensions.configure<PublishingExtension>("publishing") {
        repositories.withType<MavenArtifactRepository>()
            .matching { it.name == "localDev" }
            .configureEach {
                val pluginBuild = layout.buildDirectory.dir("../../fluxo-kmp-conf/build")
                url = uri(pluginBuild.map { it.dir("compatibility/local-maven") })
            }
    }
}

buildConfig {
    className("BuildConstants")
    packageName("fluxo.settings.data")
    buildConfigField("String", "PLUGIN_VERSION", "\"$version\"")
    buildConfigField("String", "KSP_PLUGIN_VERSION", "\"${libs.versions.ksp.get()}\"")
    buildConfigField(
        "String",
        "GRADLE_PLUGIN_PUBLISH_PLUGIN_VERSION",
        "\"${libs.plugins.gradle.plugin.publish.get().version}\"",
    )
    buildConfigField(
        "String",
        "DEPS_ANALYSIS_PLUGIN_VERSION",
        "\"${libs.plugins.deps.analysis.get().version}\"",
    )
    buildConfigField(
        "String",
        "FLUXO_BCV_JS_PLUGIN_VERSION",
        "\"${libs.plugins.fluxo.bcv.js.get().version}\"",
    )
}

// The same list as the main plugin's: this one runs in every consumer's build too.
val checkForbiddenGradleApi = tasks.register<CheckForbiddenApis>("checkForbiddenGradleApi") {
    group = "verification"
    description = "Fails on Gradle API that slows down or breaks consumers (compat/forbidden-gradle-api.txt)."
    classesDirs = sourceSets.main.get().output.classesDirs
    classpath = sourceSets.main.get().compileClasspath
    signaturesFiles = files(rootProject.file("compat/forbidden-gradle-api.txt"))
    suppressAnnotations = setOf("fluxo.annotation.AllowedGradleApi")
    targetCompatibility = "17"
}

tasks.named("check") { dependsOn(checkForbiddenGradleApi) }
