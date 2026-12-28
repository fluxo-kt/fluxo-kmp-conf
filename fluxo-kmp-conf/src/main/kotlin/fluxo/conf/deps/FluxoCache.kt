package fluxo.conf.deps

import fluxo.conf.FluxoKmpConfContext
import fluxo.conf.impl.isRootProject
import fluxo.conf.impl.withType
import fluxo.log.d
import fluxo.log.l
import java.io.ByteArrayOutputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.net.URLClassLoader
import org.gradle.api.Action
import org.gradle.api.Task
import org.gradle.api.logging.Logger
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.gradle.language.base.plugins.LifecycleBasePlugin.CLEAN_TASK_NAME

internal object FluxoCache {

    @Volatile
    private var logger: Logger? = null

    /**
     * Clear the [FluxoCache] when the user does a clean
     *
     * @TODO: Make it a task?
     */
    internal fun bindToProjectLifecycle(ctx: FluxoKmpConfContext) {
        val project = ctx.project
        if (project.isRootProject) this.logger = project.logger

        // The same for all modules of this build, different in the next one.
        val cacheKey = System.identityHashCode(ctx.build)
        val clearFluxoCache = Action<Task> {
            doLast {
                clearOnce(cacheKey)
            }
        }
        project.plugins.withType<LifecycleBasePlugin>().configureEach {
            project.tasks.named(CLEAN_TASK_NAME)
                .configure(clearFluxoCache)
        }
    }


    private val cache = HashMap<SerializedKey, URLClassLoader>()

    @Synchronized
    fun classloader(state: JarState): ClassLoader {
        return cache.computeIfAbsent(SerializedKey(state)) {
            logger?.d(
                "Allocating an additional ClassLoader for key={} Cache.size was {}",
                state,
                cache.size,
            )
            URLClassLoader(state.jarUrls(), javaClass.classLoader)
        }
    }


    /**
     * Closes all cached classloaders.
     */
    private fun clear() {
        synchronized(this) {
            val values = ArrayList(cache.values)
            cache.clear()
            values
        }.run {
            forEach { it?.close() }
            if (isNotEmpty()) {
                logger?.l("Cleared $size dynamic plugins classloaders")
            }
        }
    }

    @Volatile
    private var lastClear: Any? = null

    fun clearOnce(key: Any?): Boolean {
        synchronized(this) {
            if (key != null && key == lastClear) {
                return false
            }
            lastClear = key
        }
        clear()
        return true
    }


    private class SerializedKey(key: Serializable) {
        private val serialized = ByteArrayOutputStream()
            .also { bytes -> ObjectOutputStream(bytes).use { it.writeObject(key) } }
            .toByteArray()

        private val hashCode = serialized.contentHashCode()

        override fun equals(other: Any?) =
            (other is SerializedKey && serialized.contentEquals(other.serialized))

        override fun hashCode() = hashCode
    }
}
