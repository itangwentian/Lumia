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
        updatedAt: Long = 1000L,
    ) = CoverRecord(
        mediaKey = key,
        fileName = "cover.webp",
        source = CoverSource.VIDEO_FRAME,
        version = version,
        updatedAt = updatedAt,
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
    fun multipleMatchingOldRecordsReuseMostRecentlyUpdated() {
        val incoming = identity(objectId = "new-object")
        val firstKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "old-a")
        val secondKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "old-b")
        val existing = listOf(
            record(firstKey, identity(objectId = "old-a"), updatedAt = 1000L),
            record(secondKey, identity(objectId = "old-b"), updatedAt = 2000L),
        )
        val key = CoverIdentityPolicy.resolve(incoming, existing)
        assertEquals(secondKey, key)
    }

    @Test
    fun stalePrimaryForDifferentContentStillReusesMatchingOldRecord() {
        // 真实场景：MiniDLNA 重扫后 objectId 顺移，新 objectId 的主键记录还残留着下一部影片的封面。
        val incoming = identity(objectId = "64$1$39", fileName = "恶人传", sizeBytes = 1315055397L, durationMs = 6592910L)
        val primary = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, incoming.objectId)
        val oldKey = CoverIdentityPolicy.primaryKey(incoming.deviceUdn, "64$1$38")
        val staleOther = identity(objectId = "64$1$39", fileName = "逍遥法外", sizeBytes = 1147450212L, durationMs = 8102836L)
        val existing = listOf(
            record(primary, staleOther),
            record(oldKey, incoming.copy(objectId = "64$1$38")),
        )
        assertEquals(oldKey, CoverIdentityPolicy.resolve(incoming, existing))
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
