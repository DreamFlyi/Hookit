package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class ClipboardSaveReadScopeTest {
    @Test fun leadingWhitespaceDoesNotRejectValidLongContent() {
        val original = " ".repeat(8000) + "正文"
        assertEquals("正文", ClipboardSavePreview.create(original, 50000))
        assertNull(ClipboardSavePreview.create(original, 8000))
        assertNull(ClipboardSavePreview.create(" ".repeat(9000), 50000))
        assertNull(ClipboardSavePreview.create("a".repeat(7000), 50000))
    }

    @Test fun persistenceReadsRetainTheCompleteOriginalContentObject() {
        data class StyledContent(val text: String, val spans: List<Any>)
        val marker = Any()
        val original = StyledContent("正文".repeat(9000), listOf(marker))
        val preview = StyledContent(ClipboardSavePreview.create(original.text, 50000)!!, emptyList())
        val editor = Any()
        val scope = ClipboardSaveReadScope<Any, StyledContent>()
        fun read() = scope.replacement(editor) ?: original
        scope.within(editor, preview) {
            assertTrue(read().text.length <= 7000)
            val persisted = read()
            assertSame(original, persisted)
            assertEquals(18000, persisted.text.length)
            assertSame(marker, persisted.spans.single())
            assertSame(original, read())
        }
        assertSame(original, read())
    }

    @Test fun consumesOnlyTheMatchingEditorsFirstRead() {
        val scope = ClipboardSaveReadScope<Any, String>()
        val editor = Any()
        scope.within(editor, "validation") {
            assertNull(scope.replacement(Any()))
            assertEquals("validation", scope.replacement(editor))
            assertNull(scope.replacement(editor))
        }
        assertNull(scope.replacement(editor))
    }

    @Test fun nestedSavesAndFailuresRestoreThePreviousRead() {
        val scope = ClipboardSaveReadScope<Any, String>()
        val editor = Any()
        scope.within(editor, "outer") {
            assertThrows(IllegalStateException::class.java) {
                scope.within(editor, "inner") {
                    assertEquals("inner", scope.replacement(editor))
                    error("host failure")
                }
            }
            assertEquals("outer", scope.replacement(editor))
        }
        assertNull(scope.replacement(editor))
    }

    @Test fun anotherThreadCannotConsumeTheValidationRead() {
        val scope = ClipboardSaveReadScope<Any, String>()
        val editor = Any()
        scope.within(editor, "validation") {
            var otherRead: String? = "unread"
            Thread { otherRead = scope.replacement(editor) }.apply { start(); join() }
            assertNull(otherRead)
            assertEquals("validation", scope.replacement(editor))
        }
    }
}
