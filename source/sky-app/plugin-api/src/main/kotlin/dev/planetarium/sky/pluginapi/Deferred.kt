package dev.planetarium.sky.pluginapi

/**
 * Marks a contract or placeholder that corresponds to an incomplete or provisional entry
 * in `docs/PLAN.md` Section 2 ("未完工登记表").
 *
 * Verified by `DeferredRegistryTest` and listed by `./gradlew deferredReport`.
 */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.FIELD,
    AnnotationTarget.VALUE_PARAMETER,
    AnnotationTarget.TYPEALIAS,
)
annotation class Deferred(val id: String)

/**
 * Thrown at runtime if a caller invokes an API whose milestone/registry item is still deferred.
 */
class DeferredFeatureException(val deferredId: String, message: String? = null) :
    UnsupportedOperationException(message ?: "Feature $deferredId is deferred (see docs/PLAN.md Section 2).")
