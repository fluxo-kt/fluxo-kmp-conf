package fluxo.conf.impl.kotlin

import fluxo.annotation.VersionGated
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinWasmWasiTargetDsl

/**
 * Whether Kotlin packs WASI binaries as WebAssembly components (from 2.5.20). Node.js can't run
 * those: its test runner calls an entry point they no longer export, so it runs no test. And
 * packing an executable fails for a library, which has no `main` and so no `_start`.
 */
internal val kotlinPacksWasiComponents: Boolean
    get() = KOTLIN_PLUGIN_VERSION >= KOTLIN_2_5_20

/** Runs WASI tests and applications in Wasmtime, the runtime Kotlin supports for components. */
@VersionGated
@OptIn(ExperimentalWasmDsl::class)
internal fun KotlinWasmWasiTargetDsl.runInWasmtime() = wasmtime()
