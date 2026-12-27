package hyunh.artemis.buildlogic.fixture.api

/** Compiled classes for [hyunh.artemis.buildlogic.PublicApiTest] to read. */
public open class Sample internal constructor(public val name: String) {
    public var note: String? = null

    public fun greet(target: String?): String = "$name $target"

    protected fun guarded() {}

    internal fun hidden() {}

    private fun secret() {}
}

private class Hidden
