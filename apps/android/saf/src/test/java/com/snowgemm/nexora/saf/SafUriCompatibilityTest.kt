package com.snowgemm.nexora.saf

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafUriCompatibilityTest {
    @Test
    fun recognizesRootTreeUriPath() {
        assertTrue(isTreeDocumentPath(listOf("tree", "primary:Documents")))
    }

    @Test
    fun recognizesDescendantDocumentUriWithTreePrefix() {
        assertTrue(
            isTreeDocumentPath(
                listOf("tree", "primary:Documents", "document", "primary:Documents:world")
            )
        )
    }

    @Test
    fun rejectsPlainDocumentUri() {
        assertFalse(isTreeDocumentPath(listOf("document", "primary:Documents:world")))
    }

    @Test
    fun rejectsTreeUriWithoutDocumentId() {
        assertFalse(isTreeDocumentPath(listOf("tree")))
    }

    @Test
    fun rejectsEmptyPath() {
        assertFalse(isTreeDocumentPath(emptyList()))
    }
}
