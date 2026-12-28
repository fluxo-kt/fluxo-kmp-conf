package fluxo.conf

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Opcodes

/**
 * A static outlives the build: the Gradle daemon keeps the plugin's classes and runs the next
 * build, or another project, with whatever the last one left there. One such "already reported"
 * flag made every second build add fewer actions to the Lint tasks, so Gradle ran Lint again
 * although nothing had changed.
 *
 * State of one build belongs in `FluxoBuild`, or in a build service when tasks read it. A static
 * may stay only when its value is the same in every build, or is assigned at the start of each;
 * name it below with the reason.
 *
 * Not seen here: a mutable collection behind a `Map`, `Set` or `List` type.
 */
class StaticStateTest {

    private val allowed = mapOf(
        "fluxo/log/LoggerUtilsKt.SHOW_DEBUG_LOGS" to "assigned at the start of every build",
        "fluxo/conf/impl/kotlin/KotlinVersionTableKt.KOTLIN_PLUGIN_VERSION" to
            "assigned at the start of every build",
        "fluxo/conf/impl/kotlin/KotlinVersionTableKt.KOTLIN_PLUGIN_VERSION_STRING" to
            "assigned at the start of every build",
        "fluxo/conf/impl/kotlin/SetupJvmCompatibilityKt.KOTLIN_MAX_JVM_TARGET\$delegate" to
            "read from the Kotlin plugin's classes, which this class loader fixes",
        "fluxo/conf/impl/OsUtilsKt.currentOS\$delegate" to "the machine's own fact",
        "fluxo/log/ReportProblemKt.GROUP\$delegate" to "a constant",
        "fluxo/conf/deps/FluxoCache.cache" to
            "class loaders shared between builds on purpose, keyed by the jars' state",
        "fluxo/conf/deps/FluxoCache.lastClear" to "the build whose `clean` last emptied `cache`",
        "fluxo/conf/deps/FluxoCache.logger" to "assigned at the start of every build",
        "fluxo/shrink/ParseJvmApiDumpKt.ALLOWED_CLASS_MODIFIERS" to "a constant",
    )

    @Test
    fun noStateOutlivesTheBuild() {
        val known = "fluxo/conf/deps/FluxoCache.class"
        val url = checkNotNull(javaClass.classLoader.getResource(known)) { "$known is not found" }
        val classes = File(url.toURI()).path.removeSuffix(known).let(::File)
        val found = classes.walkTopDown()
            .filter { it.extension == "class" }
            .flatMap { mutableStatics(it.readBytes()) }
            .toSortedSet()
        assertEquals(
            emptySet(),
            found - allowed.keys,
            "Statics that carry state into the daemon's next build. Move each to FluxoBuild, or " +
                "to a build service when a task reads it",
        )
        assertEquals(emptySet(), allowed.keys - found, "Gone from the code: delete from `allowed`")
    }

    private fun mutableStatics(bytes: ByteArray): List<String> {
        val fields = mutableListOf<String>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                private var owner = ""

                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    owner = name
                }

                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor? {
                    val isStatic = access and Opcodes.ACC_STATIC != 0
                    val isFinal = access and Opcodes.ACC_FINAL != 0
                    if (isStatic && (!isFinal || MUTABLE_TYPE.containsMatchIn(descriptor))) {
                        fields += "$owner.$name"
                    }
                    return null
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return fields
    }

    private companion object {
        /** `Lazy` too: it keeps what the first build of the daemon computed. */
        private val MUTABLE_TYPE = Regex(
            "^L(java/util/concurrent/.*|kotlin/Lazy|java/lang/ThreadLocal|" +
                "java/util/\\w*(Array|Hash|Tree|Linked|Weak|Identity)\\w*);$",
        )
    }
}
