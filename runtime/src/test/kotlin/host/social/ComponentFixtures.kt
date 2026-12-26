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
    fun parseElement(context: Context, path: Path, element: Element, a: Int, b: Int, c: Boolean): Component = Component("original")
}
class Element(val payload: String) {
    fun serialize(): ByteArray = payload.toByteArray(Charsets.ISO_8859_1)
}
