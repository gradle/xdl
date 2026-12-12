package xdl.editor.presentation

// JUnit's assertion names over kotest's matchers.
//
// Deliberate: the specs that share their cases with a client's tests use these names, and not kotest's matchers, as
// those tests do (`docs/specs/visual-editor-ux.md` §9). A case then reads the same in both.

import io.kotest.matchers.shouldBe

fun assertEquals(expected: Any?, actual: Any?) { actual shouldBe expected }

fun assertNull(actual: Any?) { actual shouldBe null }

fun assertTrue(actual: Boolean) { actual shouldBe true }

fun assertFalse(actual: Boolean) { actual shouldBe false }
