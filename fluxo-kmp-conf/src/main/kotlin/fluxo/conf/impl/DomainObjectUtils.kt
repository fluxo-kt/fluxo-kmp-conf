@file:Suppress("EXTENSION_SHADOWED_BY_MEMBER", "TooManyFunctions")

package fluxo.conf.impl

import org.gradle.api.DomainObjectCollection
import org.gradle.api.DomainObjectSet
import org.gradle.api.NamedDomainObjectCollection
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.PolymorphicDomainObjectContainer
import org.gradle.api.Task
import org.gradle.api.model.ObjectFactory
import org.gradle.api.tasks.TaskCollection

internal inline fun <reified S : Any> DomainObjectCollection<in S>.withType() =
    withType(S::class.java)

/** Keeps the task type, so `named { }` stays available and `checkForbiddenGradleApi` sees tasks. */
internal inline fun <reified S : Task> TaskCollection<in S>.withType(): TaskCollection<S> =
    withType(S::class.java)


internal operator fun <T : Any> NamedDomainObjectCollection<T>.get(name: String): T =
    getByName(name)


internal fun <T : Any> NamedDomainObjectContainer<T>.maybeRegister(
    name: String,
    configure: (T.() -> Unit)? = null,
): NamedDomainObjectProvider<T> {
    val entity = when {
        has(name) -> named(name)
        else -> register(name)
    }
    if (configure != null) entity.configure(configure)
    return entity
}


internal fun <T : Any> NamedDomainObjectCollection<T>.namedOrNull(
    name: String,
): NamedDomainObjectProvider<T>? {
    return if (has(name)) named(name) else null
}

internal fun NamedDomainObjectCollection<*>.has(name: String): Boolean = name in names

internal inline fun <reified U : Any> PolymorphicDomainObjectContainer<in U>.create(
    name: String,
    noinline configuration: U.() -> Unit,
) = create(name, U::class.java, actionOf(configuration))

/**
 * Creates a new [NamedDomainObjectContainer]
 * for managing **named** objects of the specified type [T].
 *
 * @see org.gradle.api.model.ObjectFactory.domainObjectContainer
 */
internal inline fun <reified T : Any> ObjectFactory.container(): NamedDomainObjectContainer<T> =
    domainObjectContainer(T::class.java)

/**
 * Creates a new [DomainObjectSet] for managing objects of the specified type [T].
 *
 * @see org.gradle.api.model.ObjectFactory.domainObjectSet
 */
internal inline fun <reified T : Any> ObjectFactory.set(): DomainObjectSet<T> =
    domainObjectSet(T::class.java)
