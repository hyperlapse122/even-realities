package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.AppDocument
import dev.h82.evenrealities.bindings.AppStorage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DocumentParityTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun toolsNotesAndQuicklistRestoreThroughTheFeature() {
        val directory = folder.newFolder()
        withStorage(directory) { storage ->
            val tools = store(storage, AppDocument.TOOLS_SETTINGS)
            assertEquals(DocumentStatus.MISSING, tools.state.value.status)
            assertNull(tools.state.value.error)
            assertNotNull(tools.addNote(" Kept ", " across restarts "))
            val item = requireNotNull(tools.addItem("Call home"))
            assertTrue(tools.setItemChecked(item.id, true))
            assertNull(storage.readDocument(AppDocument.G2_APPS_DATA))
        }
        withStorage(directory) { storage ->
            val restored = store(storage, AppDocument.TOOLS_SETTINGS).state.value
            assertEquals(DocumentStatus.LOADED, restored.status)
            assertNull(restored.error)
            assertEquals("Kept", restored.notes.single().title)
            assertEquals("across restarts", restored.notes.single().body)
            assertEquals("Call home", restored.items.single().text)
            assertTrue(restored.items.single().checked)
        }
    }

    @Test fun g2QuicklistRestoresThroughTheFeature() {
        val directory = folder.newFolder()
        val added = withStorage(directory) { storage ->
            requireNotNull(store(storage, AppDocument.G2_APPS_DATA).addItem("Buy lenses"))
        }
        withStorage(directory) { storage ->
            val restored = store(storage, AppDocument.G2_APPS_DATA).state.value
            assertNull(restored.error)
            assertEquals(added.id, restored.items.single().id)
            assertEquals("Buy lenses", restored.items.single().text)
            assertNull(storage.readDocument(AppDocument.TOOLS_SETTINGS))
        }
    }

    @Test fun g2CorruptionBlocksLegacyFallbackAndPreservesTheDocument() {
        val directory = folder.newFolder()
        val file = directory.resolve("g2_apps_data.json").apply { writeText("not json") }
        withStorage(directory) { storage ->
            val apps = LocalDocumentStore(Result.success(storage), AppDocument.G2_APPS_DATA,
                legacyItems = { fail("Corrupt documents must not read legacy preferences"); null })
            assertEquals(DocumentStatus.CORRUPT, apps.state.value.status)
            assertTrue(apps.state.value.error.orEmpty().contains("Parsing g2_apps_data.json failed"))
            assertTrue(apps.state.value.items.isEmpty())
            assertNull(apps.addItem("Must not overwrite"))
            assertEquals("not json", file.readText())
        }
    }

    @Test fun toolsDistinguishesMalformedUnsupportedAndUnreadableDocuments() {
        val directory = folder.newFolder()
        val file = directory.resolve("tools_settings.json")
        withStorage(directory) { storage ->
            for (raw in listOf("{broken", "[]", """{"version":2,"notes":[],"items":[]}""", """{"version":1,"notes":[],"items":[{"id":"x","text":"bad","checked":"yes"}]}""")) {
                file.writeText(raw)
                val tools = store(storage, AppDocument.TOOLS_SETTINGS)
                assertEquals(raw, DocumentStatus.CORRUPT, tools.state.value.status)
                assertTrue(tools.state.value.error.orEmpty().contains("Parsing tools_settings.json failed"))
                assertNull(tools.addNote("Ignore", "Invalid storage"))
                assertEquals(raw, file.readText())
            }
            assertTrue(file.delete())
            assertTrue(file.mkdir())
            val unreadable = store(storage, AppDocument.TOOLS_SETTINGS).state.value
            assertEquals(DocumentStatus.ERROR, unreadable.status)
            assertTrue(unreadable.error.orEmpty().contains("Reading tools_settings.json failed"))
        }
    }

    @Test fun toolsReportsWriteFailureWithoutReplacingTheSavedNoteAndAllowsRetry() {
        val directory = folder.newFolder()
        withStorage(directory) { storage ->
            val tools = store(storage, AppDocument.TOOLS_SETTINGS)
            assertNotNull(tools.addNote("Saved", "original"))
            val blocking = directory.resolve("tools_settings.json.tmp").apply { assertTrue(mkdir()) }
            assertNull(tools.addNote("Lost", "draft"))
            assertEquals(DocumentStatus.ERROR, tools.state.value.status)
            assertTrue(tools.state.value.error.orEmpty().contains("Writing tools_settings.json failed"))
            assertEquals("Saved", tools.state.value.notes.single().title)
            assertEquals("Saved", store(storage, AppDocument.TOOLS_SETTINGS).state.value.notes.single().title)
            assertTrue(blocking.delete())
            assertNotNull(tools.addNote("Retry", "draft"))
            assertEquals(DocumentStatus.LOADED, tools.state.value.status)
            assertNull(tools.state.value.error)
        }
    }

    @Test fun toolsMigratesLegacyPreferencesOnTheFirstSuccessfulEdit() {
        val directory = folder.newFolder()
        withStorage(directory) { storage ->
            val tools = LocalDocumentStore(Result.success(storage), AppDocument.TOOLS_SETTINGS,
                legacyNotes = { """[{"id":"legacy-note","title":"Earlier","body":"Saved before migration"}]""" },
                legacyItems = { """[{"id":"legacy-item","text":"Buy milk","checked":true}]""" })
            assertEquals("legacy-note", tools.state.value.notes.single().id)
            assertEquals("legacy-item", tools.state.value.items.single().id)
            assertNotNull(tools.addNote("New", "after upgrade"))
        }
        withStorage(directory) { storage ->
            val reopened = store(storage, AppDocument.TOOLS_SETTINGS).state.value
            assertEquals(listOf("New", "Earlier"), reopened.notes.map { it.title })
            assertEquals("Buy milk", reopened.items.single().text)
            assertTrue(reopened.items.single().checked)
        }
    }

    @Test fun g2MigratesLegacyNoteBodiesAndQuicklistIds() {
        val directory = folder.newFolder()
        withStorage(directory) { storage ->
            val apps = LocalDocumentStore(Result.success(storage), AppDocument.G2_APPS_DATA,
                legacyNotes = { """[{"id":"legacy-note","text":"Heading\nDetails","checked":false}]""" },
                legacyItems = { """[{"id":"legacy-item","text":"Buy milk","checked":false}]""" })
            assertTrue(apps.setItemChecked("legacy-item", true))
        }
        withStorage(directory) { storage ->
            val reopened = store(storage, AppDocument.G2_APPS_DATA).state.value
            assertEquals("legacy-note", reopened.notes.single().id)
            assertEquals("Heading", reopened.notes.single().title)
            assertEquals("Heading\nDetails", reopened.notes.single().body)
            assertEquals("legacy-item", reopened.items.single().id)
            assertTrue(reopened.items.single().checked)
        }
    }

    private fun store(storage: AppStorage, document: AppDocument) =
        LocalDocumentStore(Result.success(storage), document)

    private fun <T> withStorage(directory: File, action: (AppStorage) -> T): T =
        AppStorage(directory.absolutePath).use(action)
}
