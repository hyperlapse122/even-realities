package dev.h82.evenrealities.example

import org.junit.Assert.*
import org.junit.Test

class TelepromptFilesTest {
    @Test fun customAndSavedNotesRemainSelectableByStableId() {
        val files = telepromptFiles(" Speech ", "Hello", listOf(Triple("note-uuid", "Note", "Note body")))
        assertEquals(listOf("custom", "note-uuid"), files.map { it.fileId })
        assertEquals("Speech", files[0].filename)
        assertEquals("Note body", files[1].text)
    }
    @Test fun savedNotesSuppressFallbackDemoWhenNoCustomScriptExists() {
        val files = telepromptFiles("", "", listOf(Triple("note-uuid", "Note", "Body")))
        assertEquals(listOf("note-uuid"), files.map { it.fileId })
    }
    @Test fun emptyLibraryOffersExplicitDemoScript() {
        val file = telepromptFiles("", "", emptyList()).single()
        assertEquals("demo", file.fileId)
        assertTrue(file.filename.contains("Demo"))
    }
    @Test fun startSendsTheFirstScriptWithTheWholeLibrary() {
        val payload = telepromptPresentPayload(telepromptFiles("", "", listOf(Triple("a", "First", "Body"), Triple("b", "Second", "Other"))))
        assertEquals("a", payload.getString("fileId"))
        assertEquals("First", payload.getString("title"))
        assertEquals("Body", payload.getString("text"))
        assertEquals(2, payload.getJSONArray("files").length())
    }
}
