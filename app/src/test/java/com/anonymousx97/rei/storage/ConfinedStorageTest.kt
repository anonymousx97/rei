package com.anonymousx97.rei.storage

import com.anonymousx97.rei.mem.MemStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConfinedStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun blocksTraversalAppPrivateDirsAndAllowsWhatsAppMedia() {
        val root = tempFolder.newFolder("sdcard")
        val privateDir = File(root, "secret_private").apply { mkdirs() }
        File(privateDir, "token.txt").writeText("secret")

        val androidData = File(root, "Android/data/com.example").apply { mkdirs() }
        File(androidData, "db.sqlite").writeText("nope")

        val androidObb = File(root, "Android/obb/com.game").apply { mkdirs() }
        File(androidObb, "main.obb").writeText("nope")

        val voiceDir = File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes").apply {
            mkdirs()
        }
        val voiceFile = File(voiceDir, "PTT-1.opus").apply {
            writeBytes(byteArrayOf(7, 8, 9))
        }

        val outside = tempFolder.newFile("outside.txt").apply { writeText("escape") }
        val scanned = mutableListOf<Pair<String, String>>()
        val storage = ConfinedStorage(
            allowedRoot = root,
            blockedDirs = listOf(privateDir),
            permissionGranted = { true },
            onFileWritten = { file, mime -> scanned.add(file.name to mime) }
        )

        // Blocked paths
        assertNull(storage.resolveConfined("../outside.txt"))
        assertNull(storage.resolveConfined("Android/media/../../outside.txt"))
        assertNull(storage.resolveConfined(outside.absolutePath))
        assertNull(storage.resolveConfined("Android/data/com.example/db.sqlite"))
        assertNull(storage.resolveConfined("Android/obb/com.game/main.obb"))
        assertNull(storage.resolveConfined("secret_private/token.txt"))
        assertNull(storage.resolveConfined("bad\\path.txt"))
        assertNull(storage.resolveConfined("null\u0000byte.txt"))

        // Allowed WhatsApp voice note path
        val (entries, listErr) = storage.list("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes")
        assertNull(listErr)
        assertEquals(listOf("PTT-1.opus"), entries?.map { it.name })

        // Root list excludes blocked directories
        val (rootEntries, _) = storage.list("")
        assertFalse(rootEntries.orEmpty().any { it.name == "secret_private" })

        // readMem & writeMedia
        val memStore = MemStore()
        val (memId, readErr) = storage.readMem("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/PTT-1.opus", memStore)
        assertNull(readErr)
        assertNotNull(memId)
        assertArrayEquals(voiceFile.readBytes(), memStore.get(memId!!)?.bytes)

        val (writeBlocked, _) = storage.writeMedia("root_file.bin", memId, memStore)
        assertFalse(writeBlocked)
        val (writePrivateBlocked, _) = storage.writeMedia("Android/data/com.example/out.bin", memId, memStore)
        assertFalse(writePrivateBlocked)
        val (writeOk, writeErr) = storage.writeMedia("Download/copied.opus", memId, memStore)
        assertTrue(writeErr.orEmpty(), writeOk)
        assertArrayEquals(voiceFile.readBytes(), File(root, "Download/copied.opus").readBytes())
        assertEquals(listOf("copied.opus" to "audio/ogg"), scanned)

        // resolve() returns validated canonical path for streaming and blocks restricted dirs
        val (resolved, resolveErr) = storage.resolve("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/PTT-1.opus")
        assertNull(resolveErr)
        assertEquals(voiceFile.canonicalPath, resolved)

        val (blockedData, blockedDataErr) = storage.resolve("Android/data/com.example/db.sqlite")
        assertNull(blockedData)
        assertEquals("path denied", blockedDataErr)

        val (blockedObb, blockedObbErr) = storage.resolve("Android/obb/com.game/main.obb")
        assertNull(blockedObb)
        assertEquals("path denied", blockedObbErr)

        val (blockedTrav, _) = storage.resolve("../outside.txt")
        assertNull(blockedTrav)
    }
}
