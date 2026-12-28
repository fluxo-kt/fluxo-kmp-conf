package fluxo.annotation

/**
 * Marks code that calls API banned by `compat/forbidden-gradle-api.txt` on purpose; [reason] says
 * why the usual replacement doesn't do here.
 *
 * `checkForbiddenGradleApi` skips marked code, so keep a marked function down to the call. A lambda
 * compiles to a method of its own that carries no annotation: call a marked function from it.
 */
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.CLASS,
)
internal annotation class AllowedGradleApi(val reason: String)
