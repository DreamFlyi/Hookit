package host.social

class Context
class Path(val text: StringBuilder)
open class Component(val value: String)
class Wrapper(@JvmField val value: Component)
class EmptyFactory {
    companion object {
        @JvmStatic fun create(context: Context): Wrapper = Wrapper(Component("empty"))
    }
}
class Parser {
    fun parse(context: Context, path: Path, a: Int, b: Int, c: Int, d: Int): Component = Component("original")
}
