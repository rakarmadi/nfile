package dev.raka.nfile.net

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class NetTest {
    /** Nextcloud-style multistatus: base path with spaces, absolute and encoded hrefs, the folder itself first. */
    @Test
    fun webdavListingIsRelativeToBaseAndDecoded() {
        val xml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/remote.php/dav/files/raka/Foto%20Liburan/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
              <d:response><d:href>/remote.php/dav/files/raka/Foto%20Liburan/bali%20%231.jpg</d:href>
                <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>1234</d:getcontentlength>
                <d:getlastmodified>Mon, 12 Oct 2026 08:30:00 GMT</d:getlastmodified></d:prop></d:propstat></d:response>
              <d:response><d:href>https://cloud.example.com/remote.php/dav/files/raka/Foto%20Liburan/Album/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
            </d:multistatus>
        """.trimIndent()
        val base = "https://cloud.example.com/remote.php/dav/files/raka/".toHttpUrl()
        val e = DavFs.parseMultistatus(xml, base)
        assertEquals(listOf("/Foto Liburan", "/Foto Liburan/bali #1.jpg", "/Foto Liburan/Album"), e.map { it.path })
        assertEquals(listOf(true, false, true), e.map { it.isDir })
        assertEquals(1234L, e[1].size)
        assertEquals(1_791_793_800_000L, e[1].modified)
    }

    @Test
    fun remotePathHelpers() {
        assertEquals("/a/b", rjoin("/a", "b"))
        assertEquals("/b", rjoin("/", "b"))
        assertEquals("/", rparent("/a"))
        assertEquals("/a", rparent("/a/b/"))
    }
}
