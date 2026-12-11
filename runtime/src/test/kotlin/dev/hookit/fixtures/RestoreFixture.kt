package dev.hookit.fixtures

/** Records that a constructor body actually ran, which is the signal a real restore depends on. */
object RestoreLog {
    @Volatile var executions = 0
    fun reset() { executions = 0 }
}

/**
 * The no-argument constructor is what the sweep is allowed to run: it can be satisfied with real
 * values. The `String?` overload exists to prove that a reference-parameter constructor is never
 * picked, because passing `null` into it is what made hosts dereference a null argument.
 */
class RestoreFixture(val value: String?) {
    constructor() : this(null)

    init { RestoreLog.executions++ }
}

/** Only a reference-parameter constructor: the sweep must skip it instead of passing null. */
class ReferenceOnlyFixture(val value: String?) {
    init { RestoreLog.executions++ }
}

class ThrowingFixture {
    init { throw IllegalStateException("host failure") }
}

class BlockingFixture {
    init { Thread.sleep(30_000) }
}

/** Cheap constructor: no arguments, no side effects. */
class PlainFixture

class PrimitiveFixture(val count: Int)
class WorkerFixture : Runnable {
    override fun run() = Unit
}
class StaticFixture {
    companion object { @JvmField val state = Any() }
}
class NativeFixture {
    external fun initialize()
}

object InitLog { var executions = 0 }
class StaticInitFixture {
    companion object { @JvmField val state = InitLog.executions++ }
}
