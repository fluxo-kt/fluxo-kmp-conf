package fluxo.conf.deps

import fluxo.annotation.AllowedGradleApi
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ConfigurationContainer
import org.gradle.api.artifacts.dsl.DependencyHandler
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.attributes.plugin.GradlePluginApiVersion
import org.gradle.api.model.ObjectFactory
import org.gradle.util.GradleVersion

@AllowedGradleApi("A provisioner is asked for the jars at once")
internal object GradleProvisioner {

    fun forProject(project: Project): Provisioner =
        forConfigurationContainer(project, project.configurations, project.dependencies)

    private fun forConfigurationContainer(
        project: Project,
        configurations: ConfigurationContainer,
        dependencies: DependencyHandler,
    ): Provisioner = Provisioner { withTransitives: Boolean, mavenCoords: Collection<String> ->
        try {
            val config = configurations.detachedConfiguration()
            mavenCoords.map { dependencies.create(it) }
                .forEach(config.dependencies::add)
            config.setDescription(mavenCoords.toString())
            config.setTransitive(withTransitives)
            config.isCanBeConsumed = false
            config.isCanBeResolved = true
            config.attributes { requestPluginRuntime(project.objects) }
            config.resolve()
        } catch (e: Throwable) {
            // A variant-selection failure means the artifact WAS found, so the repository
            // advice below would be wrong: Gradle's own message names the variants instead.
            // Matched by name because the class moved: `AbstractVariantSelectionException`
            // before Gradle 9, `VariantSelectionByAttributesException` (and siblings) since.
            var cause = e.cause
            while (cause != null) {
                if ("VariantSelection" in cause.javaClass.simpleName) throw e
                cause = cause.cause
            }

            var projName = project.path.substring(1).replace(':', '/')
            if (projName.isNotEmpty()) {
                projName = "$projName/"
            }
            throw GradleException(
                "You need to add a repository containing the '$mavenCoords'" +
                    " artifact in '${projName}build.gradle'.${System.lineSeparator()}" +
                    "E.g.: 'repositories { mavenCentral() }'",
                e,
            )
        }
    }

    internal class DedupingProvisioner(private val provisioner: Provisioner) : Provisioner {
        private val cache: MutableMap<Request, Set<File>> = HashMap()

        @Suppress("ReturnCount")
        override fun provisionWithTransitives(
            withTransitives: Boolean,
            mavenCoordinates: Collection<String>,
        ): Set<File> {
            val req = Request(withTransitives, mavenCoordinates)
            val result = synchronized(cache) { cache[req] }
            if (result != null) {
                return result
            }
            synchronized(cache) {
                var r = cache[req]
                if (r != null) return r
                r = provisioner.provisionWithTransitives(
                    req.withTransitives,
                    req.mavenCoords,
                )
                cache[req] = r
                return r
            }
        }
    }

    /** Models a request to the provisioner.  */
    private class Request(val withTransitives: Boolean, mavenCoords: Collection<String>) {
        val mavenCoords: List<String> = mavenCoords.toList()

        override fun hashCode(): Int =
            if (withTransitives) mavenCoords.hashCode() else mavenCoords.hashCode().inv()

        override fun equals(other: Any?): Boolean = when {
            this === other -> true

            other is Request ->
                other.withTransitives == withTransitives && other.mavenCoords == mavenCoords

            else -> false
        }

        override fun toString(): String {
            val coords: String = mavenCoords.toString()
            val builder = StringBuilder()
            builder.append(coords, 1, coords.length - 1) // strip off []
            if (withTransitives) {
                builder.append(" with transitives")
            } else {
                builder.append(" no transitives")
            }
            return builder.toString()
        }
    }
}

/**
 * Requests what Gradle itself requests when it resolves a plugin for a build script: the runtime
 * jar of a library, for the standard JVM, built for the running Gradle's plugin API.
 *
 * Without them a plugin that publishes Gradle-version variants is ambiguous: Kotlin 2.5.0's
 * `kotlin-sam-with-receiver` has both a fixed variant and `gradle96*` ones, and resolving it on
 * Gradle 9.0 failed "cannot choose between the following variants". Gradle's compatibility rule
 * for `org.gradle.plugin.api-version` accepts variants built for this Gradle or older, so 9.0
 * gets the fixed variant and 9.6+ the `gradle96` one. Components that publish no such attributes
 * (plain POM modules) still match.
 */
private fun AttributeContainer.requestPluginRuntime(objects: ObjectFactory) {
    attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
    attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
    attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
    attribute(
        LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
        objects.named(LibraryElements::class.java, LibraryElements.JAR),
    )
    attribute(
        TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
        objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
    )
    attribute(
        GradlePluginApiVersion.GRADLE_PLUGIN_API_VERSION_ATTRIBUTE,
        objects.named(GradlePluginApiVersion::class.java, GradleVersion.current().version),
    )
}
