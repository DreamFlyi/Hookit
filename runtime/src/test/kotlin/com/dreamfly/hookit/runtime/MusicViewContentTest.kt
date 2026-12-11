package com.dreamfly.hookit.runtime

import org.junit.Assert.*
import org.junit.Test

class MusicViewContentTest {
    private data class Node(val visible: Boolean = true, val spacer: Boolean = false, val children: List<Node>? = null)
    private fun content(node: Node) = MusicViewContent.hasContent(node, Node::visible, Node::spacer, Node::children)

    @Test fun removedCardsAndEmptyWrappersDoNotReserveARow() {
        val hiddenCard = Node(visible = false)
        val emptyCardWrapper = Node(children = listOf(hiddenCard))
        val guideline = Node(spacer = true)
        assertFalse(content(Node(children = listOf(emptyCardWrapper, hiddenCard, guideline))))
        assertFalse(content(Node(children = emptyList())))
    }

    @Test fun anUnrelatedVisibleSectionKeepsTheContainer() {
        val hiddenCard = Node(visible = false)
        val otherSection = Node(children = listOf(Node()))
        assertTrue(content(Node(children = listOf(hiddenCard, otherSection))))
    }

    @Test fun invisibleAncestorsAndSpaceChildrenDoNotCountAsContent() {
        assertFalse(content(Node(visible = false, children = listOf(Node()))))
        assertFalse(content(Node(children = listOf(Node(spacer = true)))))
    }
}
