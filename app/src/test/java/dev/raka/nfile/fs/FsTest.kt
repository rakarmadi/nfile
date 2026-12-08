package dev.raka.nfile.fs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

class FsTest {
    @Test
    fun naturalOrder() {
        val names = listOf("IMG_10.jpg", "img_2.jpg", "IMG_1.jpg", "a", "IMG_002.jpg", "B")
        assertEquals(listOf("a", "B", "IMG_1.jpg", "img_2.jpg", "IMG_002.jpg", "IMG_10.jpg"), names.sortedWith(NaturalOrder))
    }

    @Test
    fun trashRoundTripNeverOverwrites() {
        val vol = Files.createTempDirectory("vol").toFile()
        try {
            val f = File(vol, "Download/a.txt").apply { parentFile!!.mkdirs(); writeText("one") }
            val item = TrashBin.put(f.path, vol.path, now = 1_000)
            assertFalse(f.exists())
            assertEquals(listOf(f.path), TrashBin.list(listOf(vol.path)).map { it.originalPath })

            f.writeText("two") // original path re-used while the first copy sits in the trash
            assertEquals(File(vol, "Download/a (1).txt").path, TrashBin.restore(item))
            assertEquals("two", f.readText())
            assertEquals("one", File(vol, "Download/a (1).txt").readText())
            assertTrue(TrashBin.list(listOf(vol.path)).isEmpty())

            TrashBin.put(f.path, vol.path, now = 1_000)
            TrashBin.purgeExpired(listOf(vol.path), now = 1_000 + TrashBin.KEEP_DAYS * 86_400_000L + 1)
            assertTrue(TrashBin.list(listOf(vol.path)).isEmpty())
            assertTrue(File(vol, "${TrashBin.DIR}/files").list()!!.isEmpty())
        } finally {
            deleteTreeNoFollow(vol)
        }
    }

    @Test
    fun deleteTreeNoFollowDoesNotWipeSymlinkTarget() {
        val base = Files.createTempDirectory("symtest").toFile()
        try {
            val victimDir = File(base, "victim").apply { mkdirs() }
            val victimFile = File(victimDir, "keep.txt").apply { writeText("important") }
            val container = File(base, "container").apply { mkdirs() }
            val link = File(container, "link-to-victim").toPath()
            Files.createSymbolicLink(link, victimDir.toPath())

            assertTrue(deleteTreeNoFollow(container))
            assertFalse(Files.exists(container.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertTrue(victimDir.isDirectory)
            assertTrue(victimFile.exists())
            assertEquals("important", victimFile.readText())
        } finally {
            deleteTreeNoFollow(base)
        }
    }

    @Test
    fun safeChildRejectsTraversalNames() {
        val base = Files.createTempDirectory("safe").toFile()
        try {
            assertEquals(File(base, "ok.txt").canonicalFile, safeChild(base, "ok.txt").canonicalFile)
            listOf("", ".", "..", "../escape", "a/b", "a\\b", "bad\u0000name").forEach { bad ->
                assertFalse("expected unsafe: $bad", isSafeEntryName(bad))
                assertThrows(IOException::class.java) { safeChild(base, bad) }
            }
        } finally {
            deleteTreeNoFollow(base)
        }
    }

    @Test
    fun trashRejectsEscapingTrashInfo() {
        val base = Files.createTempDirectory("trashescape").toFile()
        try {
            val vol = File(base, "vol").apply { mkdirs() }
            val outside = File(base, "outside/secret.txt")
            File(vol, "${TrashBin.DIR}/files").mkdirs()
            File(vol, "${TrashBin.DIR}/info").mkdirs()
            File(vol, "${TrashBin.DIR}/files/evil").writeText("payload")
            File(vol, "${TrashBin.DIR}/info/evil.trashinfo").writeText("1000\n${outside.path}")

            assertTrue(TrashBin.list(listOf(vol.path)).isEmpty())
            val forged = TrashBin.Item("evil", vol.path, outside.path, 1_000, false, 7)
            assertThrows(IOException::class.java) { TrashBin.restore(forged) }
            assertFalse(outside.parentFile!!.exists())
        } finally {
            deleteTreeNoFollow(base)
        }
    }
}
