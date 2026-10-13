package dev.raka.nfile.fs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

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
            vol.deleteRecursively()
        }
    }
}
