/*
 * Adapted from JetBrains Compose Multiplatform and changed since:
 * `providerUtils.kt`.
 * Copyright 2020-2023 JetBrains s.r.o. and respective authors and developers.
 * That code is licensed under the Apache License, Version 2.0, see NOTICE.
 */

package fluxo.gradle

import fluxo.conf.impl.uncheckedCast
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.provider.SetProperty


internal inline fun <reified T : Any> ObjectFactory.nullableProperty(): Property<T> =
    uncheckedCast(property(T::class.java))


internal inline fun <reified T : Any> ObjectFactory.notNullProperty(): Property<T> =
    property(T::class.java)

internal inline fun <reified T : Any> ObjectFactory.notNullProperty(defaultValue: T): Property<T> =
    property(T::class.java).convention(defaultValue)

internal inline fun <reified T : Any> ObjectFactory.notNullProperty(
    defaultValue: Provider<T>,
): Property<T> = property(T::class.java).convention(defaultValue)


internal inline fun <reified T : Any> ObjectFactory.listProperty(): ListProperty<T> =
    listProperty(T::class.java)


internal inline fun <reified T : Any> ObjectFactory.setProperty(): SetProperty<T> =
    setProperty(T::class.java)

internal operator fun Provider<Boolean>.not(): Provider<Boolean> = map { !it }
