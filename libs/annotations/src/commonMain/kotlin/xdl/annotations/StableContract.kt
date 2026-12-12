package xdl.annotations

/**
 * The mark of a declaration of a published module that is in the stable contract (`docs/specs/stable-contract.md`
 * §1). What it covers on a type and on a member is §2, and how an annotated declaration changes is §5.
 *
 * Its retention is binary, since the checks of §3 read it from the class files. They name it by its qualified name,
 * as `STABLE_CONTRACT_DESCRIPTOR` in `StableContractClasses.kt` of `:xdl-stable-contract` spells it.
 */
@MustBeDocumented
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.TYPEALIAS,
)
annotation class StableContract
