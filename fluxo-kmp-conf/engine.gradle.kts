// What the published plugin and `self` have in common: they compile the same sources (`self` applies
// them to this repository), so both need the same dependencies, generated constants and catalogue.
// Both build scripts apply this file. A script applied this way sees neither the `libs` accessors
// nor the classes of the project's plugins, hence the lookups by name; a wrong name stops the build.

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
fun library(alias: String): Provider<MinimalExternalModuleDependency> =
    catalog.findLibrary(alias).get()
fun plugin(alias: String): PluginDependency = catalog.findPlugin(alias).get().get()
fun marker(alias: String): String = plugin(alias).run { "$pluginId:$pluginId.gradle.plugin:$version" }

// A task, not code that runs while configuring: a configuration-cache hit skips that code, so the
// first jar after `clean` would ship without the catalogue and nothing would fail.
val bundledVersionCatalog = tasks.register<Sync>("bundledVersionCatalog") {
    description = "Copies the version catalogue, without comments, into the plugin's resources."
    from("../gradle/libs.versions.toml") {
        rename { "fluxo.versions.toml" }
        filter { line -> line.substringBefore('#').trim().ifEmpty { null } }
    }
    into(layout.buildDirectory.dir("generated/sources/fluxo/resources"))
}

extensions.getByType<SourceSetContainer>().named("main") {
    resources.srcDir(bundledVersionCatalog)
}

dependencies {
    // Bundled tool plugins are published as `prefers`, not `requires`: a version the consumer
    // declares wins, older or newer (a `requires` replaced any lower one), so FKC's code meets
    // the consumer's tool version. With none declared, ours is used.
    fun preferred(module: String, v: String) = "implementation"(module) { version { prefer(v) } }
    fun preferred(p: Provider<MinimalExternalModuleDependency>) =
        p.get().run { preferred("$module", versionConstraint.requiredVersion) }

    "implementation"(library("tomlj"))
    // Spotless util classes are used internally
    preferred(library("plugin-spotless"))
    // Both Detekt lines are configured with typed code, so both must be on FKC's classpath:
    // a plugin downloaded at runtime would be invisible to it.
    preferred(library("plugin-detekt"))
    preferred(library("plugin-detekt2"))
    // `kotlin-compiler-embeddable` is `compileOnly` so it stays off the published plugin's
    // runtime classpath. It conflicts with KGP-bundled compiler internals on the consumer's
    // buildscript classpath (KGP since 2.1.0 no longer drags it in transitively, and the
    // synthetic `BuildPerformanceMetrics.add$default` and similar helpers diverge between
    // Kotlin patch versions). When the consumer is on AGP 9 with built-in Kotlin (KGP 2.2.10
    // bundled) plus our pinned 2.2.21, Gradle's `<latest>` resolution picks 2.2.21 for
    // `kotlin-compiler-embeddable` while KGP itself stays at 2.2.10 → `NoSuchMethodError`
    // from `GradleCompilationResults` on `compileDebugKotlin`. Compile-time access is enough
    // because at runtime KGP brings `kotlin-tooling-core` (where `KotlinToolingVersion` lives)
    // and Detekt brings `kotlin-compiler-embeddable` transitively at the consumer-applied
    // version, so reflective callers see a self-consistent classpath.
    "compileOnly"(library("kotlin-compiler-embeddable"))
    // ASM for bytecode verification.
    "implementation"(library("asm"))

    "implementation"(platform(library("okhttp-bom")))

    "compileOnly"(library("ktlint"))

    "compileOnly"(library("plugin-android"))
    // Only `AndroidVersion` is used; non-transitive keeps Guava off the compile classpath.
    "compileOnly"(library("plugin-android-tools-common")) { isTransitive = false }
    "compileOnly"(library("plugin-intellij"))
    "compileOnly"(library("plugin-jetbrains-compose"))
    "compileOnly"(library("plugin-kotlin"))
    "compileOnly"(library("plugin-kotlin-compose"))
    "compileOnly"(library("plugin-ksp"))

    "compileOnly"(marker("develocity"))
    "compileOnly"(marker("kotlin-sam-receiver"))
    "compileOnly"(marker("kotlinx-binCompatValidator"))
    "compileOnly"(marker("vanniktech-mvn-publish"))
    "compileOnly"(marker("fluxo-bcv-js"))
}

extensions.getByName("buildConfig").withGroovyBuilder {
    "className"("BuildConstants")
    "packageName"("fluxo.conf.data")

    fun constant(name: String, value: Any) {
        "buildConfigField"("String", name, "\"$value\"")
    }

    /** A Gradle plugin FKC applies by id: its constants, and its classes to compile against. */
    fun appliedPlugin(alias: String, bundled: Boolean = false) {
        val plugin = plugin(alias)
        val name = alias.replace('-', '_').uppercase()
        constant("${name}_PLUGIN_ALIAS", alias)
        constant("${name}_PLUGIN_ID", plugin.pluginId)
        constant("${name}_PLUGIN_VERSION", plugin.version)
        dependencies {
            when {
                bundled -> "implementation"(marker(alias).substringBeforeLast(':')) {
                    version { prefer("${plugin.version}") }
                }
                else -> "compileOnly"(marker(alias))
            }
        }
    }

    /** A library FKC downloads at run time, only when a consumer's build needs it. */
    fun downloadedLibrary(name: String, alias: String) {
        constant(name, library(alias).get())
        dependencies { "compileOnly"(library(alias)) }
    }

    constant("PLUGIN_ID", plugin("fluxo-conf").pluginId)
    constant("PLUGIN_VERSION", catalog.findVersion("version").get())

    appliedPlugin("dokka")
    appliedPlugin("gradle-plugin-publish")
    appliedPlugin("deps-versions", bundled = true)
    appliedPlugin("deps-analysis")
    appliedPlugin("fluxo-bcv-js")
    appliedPlugin("deps-guard", bundled = true)
    appliedPlugin("task-tree")
    appliedPlugin("task-info")
    appliedPlugin("module-dependency-graph")
    appliedPlugin("build-config")
    // KSP has no plugin alias in the catalog, only its version.
    constant("KSP_PLUGIN_VERSION", catalog.findVersion("ksp").get())

    downloadedLibrary("PROGUARD_PLUGIN", "proguard-plugin")
    downloadedLibrary("PROGUARD_CORE", "proguard-core")
    downloadedLibrary("KOTLINX_METADATA_JVM", "kotlin-metadata-jvm")
    downloadedLibrary("R8", "r8")
}
