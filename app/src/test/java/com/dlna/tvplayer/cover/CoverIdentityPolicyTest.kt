package com.dlna.tvplayer.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverIdentityPolicyTest {

    private fun identity(
        udn: String = "uuid:device-1",
        objectId: String = "obj-1",
        dirPath: String? = "/Movies",
        fileName: String? = "movie.mp4",
        sizeBytes: Long? = 1024L,
        durationMs: Long? = 600_000L,
    ) = CoverIdentity(udn, objectId, dirPath, fileName, sizeBytes, durationMs)

    private fun record(
        key: String,
        identity: CoverIdentity,
        version: Int = 1,
    ) = CoverRecord(
        mediaKey = key,
        fileName = "cover.webp",
        source = CoverSource.VIDEO_FRAME,
        version = version,
        updatedAt = 1000L,
        samplePositionMs = null,
        width = 640,
        height = 360,
        identity = identity,
    )

    @Test
    fun primaryKeyDependsOnlyOnUdnAndObjectId() {
        val first = CoverIdentityPolicy.primaryKey("uuid:device-1", "obj-1")
        val second = CoverIdentityPolicy.primaryKey("uuid:device-1", "obj-1")
        assertEquals(first, second)
        assertNotEquals(first, CoverIdentityPolicy.primaryKey("uuid:device-1", "obj-2"))
        assertNotEquals(first, CoverIdentityPolicy.primaryKey("uuid:device-2", "obj-1"))
    }

    @Test
    fun matchingPrimaryRecordReusesPrimaryKey() {
        val incoming = identity()
        val primary = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, incoming.objectId)
        val key = CoverIdentityPolicy.resolve(incoming, listOf(record(primary, identity())))
        assertEquals(primary, key)
    }

    @Test
    fun conflictingContentUnderSameObjectIdDoesNotReuseOldKey() {
        val incoming = identity(fileName = "another.mp4", sizeBytes = 2048L, durationMs = 120_000L)
        val primary = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, incoming.objectId)
        val oldKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "old-object")
        val existing = listOf(record(oldKey, identity()), record(primary, identity()))
        val key = CoverIdentityPolicy.resolve(incoming, existing)
        assertNotEquals(primary, key)
        assertNotEquals(oldKey, key)
        assertEquals(CoverIdentityPolicy.conflictKey(incoming), key)
    }

    @Test
    fun rebuiltObjectIdWithCompleteUniqueIdentityReusesOldKey() {
        val incoming = identity(objectId = "new-object")
        val oldKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "old-object")
        val key = CoverIdentityPolicy.resolve(incoming, listOf(record(oldKey, identity(objectId = "old-object"))))
        assertEquals(oldKey, key)
    }

    @Test
    fun rebuiltObjectIdWithConflictingMetadataDoesNotReuseOldKey() {
        val incoming = identity(objectId = "new-object", sizeBytes = 9999L)
        val oldKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "old-object")
        val key = CoverIdentityPolicy.resolve(incoming, listOf(record(oldKey, identity(objectId = "old-object"))))
        assertEquals(CoverIdentityPolicy.primaryKey(incoming.deviceUdn, incoming.objectId), key)
        assertNotEquals(oldKey, key)
    }

    @Test
    fun incompleteIdentityIsNotConfirmed() {
        val oldKey = CoverIdentityPolicy.primaryKey("uuid:device-1", "old-object")
        val oldRecord = record(oldKey, identity(objectId = "old-object"))
        val missingDuration = identity(objectId = "new-object", durationMs = null)
        val missingSize = identity(objectId = "new-object", sizeBytes = null)
        val missingName = identity(objectId = "new-object", fileName = null)

        assertEquals(
            CoverIdentityPolicy.primaryKey("uuid:device-1", "new-object"),
            CoverIdentityPolicy.resolve(missingDuration, listOf(oldRecord)),
        )
        assertEquals(
            CoverIdentityPolicy.primaryKey("uuid:device-1", "new-object"),
            CoverIdentityPolicy.resolve(missingSize, listOf(oldRecord)),
        )
        assertEquals(
            CoverIdentityPolicy.primaryKey("uuid:device-1", "new-object"),
            CoverIdentityPolicy.resolve(missingName, listOf(oldRecord)),
        )
    }

    @Test
    fun ambiguousMultipleMatchesFallBackToPrimary() {
        val incoming = identity(objectId = "new-object")
        val firstKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "old-a")
        val secondKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "old-b")
        val existing = listOf(
            record(firstKey, identity(objectId = "old-a")),
            record(secondKey, identity(objectId = "old-b")),
        )
        val key = CoverIdentityPolicy.resolve(incoming, existing)
        assertEquals(CoverIdentityPolicy.primaryKey(incoming.deviceUdn, incoming.objectId), key)
    }

    @Test
    fun blankUdnOrObjectIdNeverSharesKeyAcrossTitles() {
        val first = identity(udn = "", objectId = "", fileName = "a.mp4")
        val second = identity(udn = "", objectId = "", fileName = "b.mp4")
        val firstKey = CoverIdentityPolicy.resolve(first, emptyList())
        val secondKey = CoverIdentityPolicy.resolve(second, emptyList())
        assertNotEquals(firstKey, secondKey)
        assertTrue(firstKey.startsWith("dlna:"))
    }

    @Test
    fun logSanitizationRemovesCredentialsAndQuery() {
        val sanitized = sanitizeUrlForLog("http://user:pass@192.168.1.10:8080/media/a.mp4?token=secret&sig=abc")
        assertEquals("192.168.1.10:8080/media/a.mp4?***", sanitized)
        assertEquals("-", sanitizeUrlForLog(null))
        assertEquals("***", sanitizeUrlForLog("not a url at all"))
    }
}
