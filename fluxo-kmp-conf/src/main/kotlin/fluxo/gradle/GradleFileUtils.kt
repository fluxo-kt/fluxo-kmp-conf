/*
 * Adapted from JetBrains Compose Multiplatform and changed since:
 * `fileUtils.kt`.
 * Copyright 2020-2023 JetBrains s.r.o. and respective authors and developers.
 * That code is licensed under the Apache License, Version 2.0, see NOTICE.
 */

package fluxo.gradle

import fluxo.conf.impl.isWindowsOs
import java.io.File
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.Provider

internal val <T : FileSystemLocation> Provider<T>.ioFile: File
    get() = get().asFile

internal val <T : FileSystemLocation> Provider<T>.ioFileOrNull: File?
    get() = orNull?.asFile


internal fun FileSystemOperations.mkdirs(vararg dirs: File) {
    for (dir in dirs) {
        dir.mkdirs()
    }
}


internal fun File.normalizedPath(base: File? = null): String {
    val path = base?.let { relativeToOrNull(it)?.path } ?: absolutePath
    return when {
        isWindowsOs -> path.replace("\\", "\\\\")
        else -> path
    }
}
