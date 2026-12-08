package dev.raka.nfile.fs

import dev.raka.nfile.priv.Priv
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ArchiveAnalyzerTest {
    /** Shape of `7zz l -slt` output: header block, `----------`, then one block per entry. */
    private val listing = """
        Listing archive: /x/a.7z

        --
        Path = /x/a.7z
        Type = 7z

        ----------
        Path = docs/bab/1.txt
        Size = 12
        Modified = 2026-10-12 08:30:00.1234567
        Attributes = A
        Encrypted = +

        Path = ../evil.txt
        Size = 1
        Attributes = A

        Path = /abs.txt
        Size = 3
        Attributes = A

        Path = empty
        Folder = +
        Attributes = D

        Path = link.txt
        Size = 10
        Mode = lrwxrwxrwx
        Symbolic Link = /etc/passwd

    """.trimIndent()

    @Test
    fun archiveIndexDropsEscapingNamesAndSynthesizesFolders() {
        val items = SevenZip.parseListing(listing, "a")
        assertEquals(listOf("docs/bab/1.txt", "../evil.txt", "/abs.txt", "empty", "link.txt"), items.map { it.path })
        assertEquals(12L, items[0].size)
        assertTrue(items[3].isDir)
        assertTrue(items[4].isSymlink)

        val idx = Archive.build("/x/a.7z", items)
        assertEquals(setOf("docs", "abs.txt", "empty"), idx.children[""]!!.map { it.name }.toSet())
        assertEquals(listOf("bab"), idx.children["docs"]!!.map { it.name })
        assertTrue(idx.children["docs"]!![0].isDir)
        assertEquals(setOf("docs/bab/1.txt", "abs.txt"), idx.files.keys)
        assertEquals("/abs.txt", idx.files["abs.txt"]!!.path) // raw name kept for 7zz
        assertEquals(listOf("docs/bab/1.txt"), idx.filesUnder("docs"))
        assertTrue(idx.encrypted)
        assertNull(Archive.clean("a/../../x"))
        assertEquals(Archive.Ref("/x/a.7z", "docs/bab"), Archive.split(Archive.join("/x/a.7z", "docs/bab")))
    }

    @Test
    fun shellStatListingParses() {
        val out = "41f9/4096/1760000000/./com.game\n81b0/1234/1760000001/save file.dat\nbad line\n"
        val e = Priv.parseStat("/storage/emulated/0/Android/data", out)
        assertEquals(listOf("com.game", "save file.dat"), e.map { it.name })
        assertTrue(e[0].isDir)
        assertEquals(0L, e[0].size)
        assertEquals(1234L, e[1].size)
        assertEquals(1_760_000_001_000L, e[1].modified)
        assertEquals("/storage/emulated/0/Android/data/save file.dat", e[1].path)
    }

    @Test
    fun analyzerSumsFoldersAndFindsOnlyTrueDuplicates() = runBlocking {
        val root = Files.createTempDirectory("vol").toFile()
        try {
            val same = ByteArray(200_000) { (it % 251).toByte() }
            val other = same.copyOf().also { it[it.size - 1] = 7 } // same size and first 64 KB, different tail
            File(root, "a").mkdirs(); File(root, "b/c").mkdirs()
            File(root, "a/x.bin").writeBytes(same)
            File(root, "b/c/y.bin").writeBytes(same)
            File(root, "b/z.bin").writeBytes(other)
            File(root, "b/small.txt").writeText("hi")

            val r = Analyzer.scan(root.path, "${root.path}/Download")
            assertEquals(4, r.files)
            assertEquals(200_000L, r.dirSizes["${root.path}/a"])
            assertEquals(400_002L, r.dirSizes["${root.path}/b"])
            assertEquals(600_002L, r.dirSizes[root.path])
            assertEquals(1, r.dupes.size)
            assertEquals(setOf("${root.path}/a/x.bin", "${root.path}/b/c/y.bin"), r.dupes[0].paths.toSet())
            assertEquals(200_000L, r.dupes[0].wasted)
        } finally {
            root.deleteRecursively()
        }
    }
}
