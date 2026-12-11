package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class ClipboardQueryBridgeTest {
    @Test fun resolvesInheritedBuilderFromDaoAbiWithoutAssumingVoidReturn() {
        val method = ClipboardQueryBridge.limitMethod(RecentDaoFixture::class.java)
        assertEquals(QueryBuilderFixture::class.java, method.declaringClass)
        assertEquals(QueryBuilderFixture::class.java, method.returnType)
        assertArrayEquals(arrayOf(Int::class.javaPrimitiveType), method.parameterTypes)
    }

    @Test fun permitsVoidBuilderSetterAndRejectsUnrelatedMethod() {
        assertEquals(Void.TYPE, ClipboardQueryBridge.limitMethod(VoidDaoFixture::class.java).returnType)
        assertThrows(IllegalArgumentException::class.java) { ClipboardQueryBridge.limitMethod(UnrelatedDaoFixture::class.java) }
        assertThrows(NoSuchMethodException::class.java) { ClipboardQueryBridge.limitMethod(MissingDaoFixture::class.java) }
    }
}

open class QueryBuilderFixture { fun f(limit: Int): QueryBuilderFixture = this }
open class DaoFixture { fun x(): QueryBuilderFixture = QueryBuilderFixture() }
class RecentDaoFixture : DaoFixture()
class VoidBuilderFixture { fun f(limit: Int) { } }
class VoidDaoFixture { fun x(): VoidBuilderFixture = VoidBuilderFixture() }
class UnrelatedBuilderFixture { fun f(limit: Int): String = "unrelated" }
class UnrelatedDaoFixture { fun x(): UnrelatedBuilderFixture = UnrelatedBuilderFixture() }
class MissingDaoFixture { fun y(): QueryBuilderFixture = QueryBuilderFixture() }
