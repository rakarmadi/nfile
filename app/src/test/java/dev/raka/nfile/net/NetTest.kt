package dev.raka.nfile.net

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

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

    @Test
    fun s3KeyAndPathMappingRoundTrips() {
        assertEquals(S3Location("bucket", ""), s3Location("bucket"))
        assertEquals(S3Location("bucket", "nested/prefix"), s3Location("/bucket/nested/prefix/"))
        assertEquals("", s3Key("", "/"))
        assertEquals("file.txt", s3Key("", "/file.txt"))
        assertEquals("/file.txt", s3Path("", "file.txt"))
        assertEquals("nested/prefix/file.txt", s3Key("nested/prefix", "/file.txt"))
        assertEquals("/file.txt", s3Path("nested/prefix", "nested/prefix/file.txt"))
        assertEquals("/child", s3Path("nested", "nested/child"))
        assertEquals(true, s3Marker("nested/"))
        assertEquals(false, s3Marker("nested/file.txt"))
    }

    @Test
    fun webdavRejectsDtdAndXxe() {
        val xxe = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <d:multistatus xmlns:d="DAV:"><d:response><d:href>/&xxe;</d:href></d:response></d:multistatus>
        """.trimIndent()
        val base = "https://cloud.example.com/".toHttpUrl()
        assertThrows(IOException::class.java) { DavFs.parseMultistatus(xxe, base) }
    }

    @Test
    fun remoteNameAndS3EndpointValidation() {
        assertEquals("report.pdf", safeRemoteName("report.pdf"))
        assertNull(safeRemoteName(".."))
        assertNull(safeRemoteName("../known_hosts"))
        assertNull(safeRemoteName("a\\b"))

        val withPath = Conn(name = "minio", proto = Proto.S3, host = "s3.example.com/custom", port = 9000, https = true, root = "b")
        assertEquals("https://s3.example.com:9000/custom", s3EndpointUri(withPath).toString())
        val explicitPort = Conn(name = "minio", proto = Proto.S3, host = "127.0.0.1:9001", port = 443, https = false, root = "b")
        assertEquals("http://127.0.0.1:9001/", s3EndpointUri(explicitPort).toString())
        val badHost = Conn(name = "bad", proto = Proto.S3, host = "bad host name", port = 443, https = true, root = "b")
        assertThrows(IOException::class.java) { s3EndpointUri(badHost) }
    }

    @Test
    fun updaterVersionComparisonAndReleaseParsing() {
        assertTrue(Updater.compareVersions("0.1.2-beta", "0.1.1-beta") > 0)
        assertTrue(Updater.compareVersions("0.1.2", "0.1.2-beta") > 0)
        assertTrue(Updater.compareVersions("0.1.2-rc.1", "0.1.2-beta") > 0)
        assertTrue(Updater.compareVersions("0.10.0-beta", "0.2.0-beta") > 0)
        assertEquals(0, Updater.compareVersions("v0.1.2-beta", "0.1.2-beta"))

        assertTrue(Updater.isTrustedGitHubHttpsUrl("https://github.com/rakarmadi/nfile/releases/download/v0.1.2-beta/nfile.apk"))
        assertFalse(Updater.isTrustedGitHubHttpsUrl("http://github.com/rakarmadi/nfile/releases/download/v0.1.2-beta/nfile.apk"))
        assertFalse(Updater.isTrustedGitHubHttpsUrl("https://evil.example.com/nfile.apk"))

        val sha = "a".repeat(64)
        assertEquals(sha, Updater.parseSha256Sidecar("$sha  nfile-0.1.2-beta.apk\n"))
        assertNull(Updater.parseSha256Sidecar("not-a-hash"))

        val json = """
            [
              {
                "tag_name": "v0.1.3-beta",
                "name": "Draft",
                "draft": true,
                "prerelease": true,
                "body": "draft notes",
                "assets": [
                  {"name": "nfile-0.1.3-beta.apk", "size": 100, "browser_download_url": "https://github.com/rakarmadi/nfile/releases/download/v0.1.3-beta/nfile-0.1.3-beta.apk"}
                ]
              },
              {
                "tag_name": "v0.1.2-beta",
                "name": "nFile 0.1.2-beta",
                "draft": false,
                "prerelease": true,
                "body": "Release notes",
                "assets": [
                  {
                    "name": "nfile-0.1.2-beta.apk",
                    "size": 7200000,
                    "digest": "sha256:$sha",
                    "browser_download_url": "https://github.com/rakarmadi/nfile/releases/download/v0.1.2-beta/nfile-0.1.2-beta.apk"
                  },
                  {
                    "name": "nfile-0.1.2-beta.apk.sha256",
                    "size": 87,
                    "browser_download_url": "https://github.com/rakarmadi/nfile/releases/download/v0.1.2-beta/nfile-0.1.2-beta.apk.sha256"
                  }
                ]
              }
            ]
        """.trimIndent()

        val rel = Updater.parseLatestRelease(json, "0.1.1-beta")
        assertNotNull(rel)
        assertEquals("0.1.2-beta", rel!!.version)
        assertEquals("nfile-0.1.2-beta.apk", rel.apkName)
        assertEquals(sha, rel.expectedSha256)
        assertNull(Updater.parseLatestRelease(json, "0.1.2-beta"))
    }

    @Test
    fun s3SigV4MatchesAwsSpecVectorAndParsesListing() {
        // Official AWS S3 SigV4 GET Object test vector.
        val headers = s3SignHeaders(
            method = "GET",
            hostHeader = "examplebucket.s3.amazonaws.com",
            canonicalUri = "/test.txt",
            query = emptyList(),
            extraHeaders = mapOf("Range" to "bytes=0-9"),
            payloadHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            accessKey = "AKIAIOSFODNN7EXAMPLE",
            secretKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            region = "us-east-1",
            now = Instant.parse("2013-05-24T00:00:00Z"),
        )
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, " +
                "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            headers["Authorization"],
        )

        assertEquals("ap-southeast-1", s3RegionFromHost("s3.ap-southeast-1.onidel.cloud"))
        assertEquals("auto", s3RegionFromHost("12345.r2.cloudflarestorage.com"))
        assertEquals("us-east-1", s3RegionFromHost("minio.local"))

        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
              <Name>rkatest</Name>
              <IsTruncated>true</IsTruncated>
              <NextContinuationToken>tok-2</NextContinuationToken>
              <Contents>
                <Key>photos/2026/a.jpg</Key>
                <LastModified>2026-10-12T08:30:00.000Z</LastModified>
                <Size>4096</Size>
              </Contents>
              <CommonPrefixes>
                <Prefix>photos/2026/bali/</Prefix>
              </CommonPrefixes>
            </ListBucketResult>
        """.trimIndent()
        val page = parseS3ListXml(xml, prefix = "photos", requestPrefix = "photos/2026/")
        assertEquals("tok-2", page.nextToken)
        assertEquals(listOf("/2026/a.jpg", "/2026/bali"), page.entries.map { it.path })
        assertEquals(listOf(false, true), page.entries.map { it.isDir })
        assertEquals(4096L, page.entries[0].size)
    }

    @Test
    fun s3PresignedUrlMatchesAwsSpecVectorAndStreamRangeParses() {
        // Official AWS S3 SigV4 query-string authentication test vector.
        val url = s3PresignGet(
            scheme = "https",
            hostHeader = "examplebucket.s3.amazonaws.com",
            canonicalUri = "/test.txt",
            accessKey = "AKIAIOSFODNN7EXAMPLE",
            secretKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            region = "us-east-1",
            expiresSeconds = 86_400,
            now = Instant.parse("2013-05-24T00:00:00Z"),
        )
        assertEquals(
            "https://examplebucket.s3.amazonaws.com/test.txt" +
                "?X-Amz-Algorithm=AWS4-HMAC-SHA256" +
                "&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20130524%2Fus-east-1%2Fs3%2Faws4_request" +
                "&X-Amz-Date=20130524T000000Z" +
                "&X-Amz-Expires=86400" +
                "&X-Amz-SignedHeaders=host" +
                "&X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404",
            url,
        )

        assertEquals(0L..99L, StreamProxy.parseByteRange("bytes=0-99", 1000))
        assertEquals(500L..999L, StreamProxy.parseByteRange("bytes=500-", 1000))
        assertEquals(800L..999L, StreamProxy.parseByteRange("bytes=-200", 1000))
        assertEquals(0L..999L, StreamProxy.parseByteRange("bytes=0-5000", 1000))
        assertNull(StreamProxy.parseByteRange("bytes=1000-", 1000))
        assertNull(StreamProxy.parseByteRange("bytes=500-100", 1000))
    }

    @Test
    fun s3MultipartXmlParsingAndCompletionBody() {
        val initXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <InitiateMultipartUploadResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
              <Bucket>rkatest</Bucket>
              <Key>big.mkv</Key>
              <UploadId>upload-abc-123</UploadId>
            </InitiateMultipartUploadResult>
        """.trimIndent()
        assertEquals("upload-abc-123", parseS3UploadId(initXml))

        val copyPartXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <CopyPartResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
              <ETag>"9b2cf535f27731c974343645a3985328"</ETag>
              <LastModified>2026-12-08T00:00:00.000Z</LastModified>
            </CopyPartResult>
        """.trimIndent()
        assertEquals("\"9b2cf535f27731c974343645a3985328\"", parseS3CopyPartEtag(copyPartXml))

        val complete = buildS3CompleteMultipartXml(listOf(1 to "\"etag1\"", 2 to "\"etag2\""))
        assertEquals(
            "<CompleteMultipartUpload>" +
                "<Part><PartNumber>1</PartNumber><ETag>&quot;etag1&quot;</ETag></Part>" +
                "<Part><PartNumber>2</PartNumber><ETag>&quot;etag2&quot;</ETag></Part>" +
                "</CompleteMultipartUpload>",
            complete,
        )
    }
}
