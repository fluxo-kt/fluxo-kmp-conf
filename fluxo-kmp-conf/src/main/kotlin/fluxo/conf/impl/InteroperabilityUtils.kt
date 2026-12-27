package fluxo.conf.impl

import org.gradle.api.Action

internal fun <T : Any> actionOf(action: T.() -> Unit): Action<T> = Action { action() }
