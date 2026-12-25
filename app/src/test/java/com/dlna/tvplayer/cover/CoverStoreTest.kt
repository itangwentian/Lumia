package com.dlna.tvplayer.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoverStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class FakeCoverIndex : CoverIndex {
        val records = LinkedHashMap<String, CoverRecord>()
        val failures = LinkedHashMap<String, CoverFailure>()
        var failReplace = false

        override fun find(mediaKey: String): CoverRecord? = records[mediaKey]
        override fun findByDeviceFile(deviceUdn: String, fileName: String): List<CoverRecord> =
            records.values.filter { it.identity.deviceUdn == deviceUdn && it.identity.fileName == fileName }

        override fun all(): List<CoverRecord> = records.values.toList()
        override fun failures(): List<CoverFailure> = failures.values.toList()

        override fun replace(record: CoverRecord, expectedVersion: Int?): Boolean {
            if (failReplace) return false
            val current = records[record.mediaKey]?.version ?: 0
            if (expectedVersion != null && current != expectedVersion) return false
            records[record.mediaKey] = record
            failures.remove(record.mediaKey)
            return true
        }

        override fun delete(mediaKey: String) {
            records.remove(mediaKey)
        }

        override fun failure(mediaKey: String): CoverFailure? = failures[mediaKey]
        override fun recordFailure(failure: CoverFailure) {
            failures[failure.mediaKey] = failure
        }
        override fun clearFailure(mediaKey: String) {
            failures.remove(mediaKey)
        }

        override fun deleteFailuresAtLeast(attempts: Int): Int {
            val stale = failures.values.filter { it.attempts >= attempts }
            stale.forEach { failures.remove(it.mediaKey) }
            return stale.size
        }
    }

    private val validBytes = "VALID-COVER-DATA".toByteArray()
    private val otherBytes = "OTHER-VALID-COVER".toByteArray()
    private val landscapeBytes = "LANDSCAPE-COVER".toByteArray()
    private val validator: (ByteArray) -> Boolean = { bytes ->
        bytes.contentEquals(validBytes) ||
            bytes.contentEquals(otherBytes) ||
            bytes.contentEquals(landscapeBytes)
    }

    private fun identity(objectId: String = "obj-1", fileName: String = "movie.mp4") =
        CoverIdentity(
            deviceUdn = "uuid:device-1",
            objectId = objectId,
            dirPath = "/Movies",
            fileName = fileName,
            sizeBytes = 1024L,
            durationMs = 600_000L,
        )

    private fun newStore(clock: () -> Long = { 1_000L }): Pair<CoverStore, FakeCoverIndex> {
        val index = FakeCoverIndex()
        return CoverStore(File(temp.root, "covers"), index, validator, clock) to index
    }

    private fun save(
        store: CoverStore,
        key: String,
        expectedVersion: Int?,
        bytes: ByteArray = validBytes,
        source: CoverSource = CoverSource.DLNA_ALBUM_ART,
        samplePositionMs: Long? = null,
        landscapeBytes: ByteArray? = null,
        frameSignature: Long? = null,
    ): CoverRecord? = store.save(
        mediaKey = key,
        expectedVersion = expectedVersion,
        bytes = bytes,
        source = source,
        width = 640,
        height = 360,
        samplePositionMs = samplePositionMs,
        identity = identity(),
        landscapeBytes = landscapeBytes,
        frameSignature = frameSignature,
    )

    @Test
    fun frameCoverSavesPortraitAndLandscapeAndCleansUpOldLandscape() {
        val (store, _) = newStore()
        val key = "dlna:key"
        val first = save(
            store, key, null,
            bytes = validBytes,
            source = CoverSource.VIDEO_FRAME,
            landscapeBytes = landscapeBytes,
            frameSignature = 42L,
        )!!
        val landscapeName = first.landscapeFileName
        assertNotNull(landscapeName)
        assertEquals(42L, first.frameSignature)
        assertTrue(store.readValid(key)!!.second.contentEquals(validBytes))
        assertTrue(store.readValid(key, landscape = true)!!.second.contentEquals(landscapeBytes))
        val landscapeFile = File(File(temp.root, "covers"), landscapeName!!)
        assertTrue(landscapeFile.isFile)

        // 新版本不再带横版图时，旧横版文件应一并清理。
        val second = save(store, key, expectedVersion = 1, bytes = otherBytes)!!
        assertNull(second.landscapeFileName)
        assertNull(store.readValid(key, landscape = true))
        assertFalse(landscapeFile.exists())
    }

    @Test
    fun saveWritesFileAndIndexAndReadValidReturnsBytes() {
        val (store, index) = newStore()
        val key = CoverIdentityPolicy.primaryKey("uuid:device-1", "obj-1")
        val record = save(store, key, null)
        assertNotNull(record)
        assertEquals(1, record!!.version)
        assertEquals(key, record.mediaKey)
        assertEquals(1, index.records.size)
        val valid = store.readValid(key)
        assertNotNull(valid)
        assertTrue(valid!!.second.contentEquals(validBytes))
        assertTrue(File(File(temp.root, "covers"), record.fileName).isFile)
    }

    @Test
    fun staleExpectedVersionIsRejectedAndOldFileKept() {
        val (store, _) = newStore()
        val key = "dlna:key"
        val first = save(store, key, null)!!
        val rejected = save(store, key, expectedVersion = 0, bytes = otherBytes)
        assertNull(rejected)
        assertEquals(1, store.version(key))
        assertTrue(store.readValid(key)!!.second.contentEquals(validBytes))
        assertTrue(File(File(temp.root, "covers"), first.fileName).isFile)
    }

    @Test
    fun newVersionReplacesIndexDeletesOldFileAndClearsFailure() {
        val (store, _) = newStore()
        val key = "dlna:key"
        val first = save(store, key, null)!!
        store.markFailure(key, "timeout")
        assertNotNull(store.failure(key))

        val second = save(store, key, expectedVersion = 1, bytes = otherBytes, samplePositionMs = 5000L)
        assertNotNull(second)
        assertEquals(2, second!!.version)
        assertEquals(5000L, second.samplePositionMs)
        assertNull(store.failure(key))
        assertFalse(File(File(temp.root, "covers"), first.fileName).exists())
        assertTrue(File(File(temp.root, "covers"), second.fileName).isFile)
        assertTrue(store.readValid(key)!!.second.contentEquals(otherBytes))
    }

    @Test
    fun invalidBytesRejectedWithoutTouchingOldVersion() {
        val (store, _) = newStore()
        val key = "dlna:key"
        save(store, key, null)
        val rejected = save(store, key, expectedVersion = 1, bytes = "bad".toByteArray())
        assertNull(rejected)
        assertEquals(1, store.version(key))
        assertTrue(store.readValid(key)!!.second.contentEquals(validBytes))
    }

    @Test
    fun indexCommitFailureRemovesNewFileAndKeepsOldVersion() {
        val (store, index) = newStore()
        val key = "dlna:key"
        val first = save(store, key, null)!!
        index.failReplace = true
        val rejected = save(store, key, expectedVersion = 1, bytes = otherBytes)
        assertNull(rejected)
        assertEquals(1, store.version(key))
        assertTrue(store.readValid(key)!!.second.contentEquals(validBytes))
        val files = File(temp.root, "covers").listFiles().orEmpty().map { it.name }
        assertEquals(listOf(first.fileName), files)
    }

    @Test
    fun writeFailureWhenDirectoryIsUnavailableKeepsOldVersion() {
        val index = FakeCoverIndex()
        val notDirectory = temp.newFile("covers")
        val store = CoverStore(notDirectory, index, validator)
        val key = "dlna:key"
        assertNull(save(store, key, null))
        assertNull(index.find(key))
    }

    @Test
    fun corruptedOrMissingFileIsClearedForRebuild() {
        val (store, index) = newStore()
        val key = "dlna:key"
        val first = save(store, key, null)!!
        val file = File(File(temp.root, "covers"), first.fileName)
        file.writeBytes("corrupted".toByteArray())
        assertNull(store.readValid(key))
        assertNull(index.find(key))
        assertFalse(file.exists())

        val second = save(store, key, null)!!
        assertTrue(File(File(temp.root, "covers"), second.fileName).delete())
        assertNull(store.readValid(key))
        assertNull(index.find(key))
        assertNotNull(save(store, key, null))
    }

    @Test
    fun autoRetryWaitsAtLeastThirtyMinutesButManualIgnoresFailure() {
        var now = 1_000_000L
        val (store, _) = newStore { now }
        val key = "dlna:key"
        assertTrue(store.canAutoRetry(key))
        store.markFailure(key, "network")
        assertEquals(1, store.failure(key)!!.attempts)
        assertFalse(store.canAutoRetry(key))
        assertFalse(store.canAutoRetry(key, now + CoverStore.AUTO_RETRY_MS - 1))
        assertTrue(store.canAutoRetry(key, now + CoverStore.AUTO_RETRY_MS))
        assertEquals(0, store.version(key))
        // 手动更新不受失败冷却影响：可直接提交成功。
        assertNotNull(save(store, key, expectedVersion = 0))
        assertNull(store.failure(key))
        store.markFailure(key, "second")
        assertEquals(1, store.failure(key)!!.attempts)
    }

    @Test
    fun resolveMediaKeyReusesOldKeyOnlyForConfirmedContent() {
        val (store, index) = newStore()
        val oldIdentity = identity(objectId = "old-obj")
        val oldKey = CoverIdentityPolicy.primaryKey(oldIdentity.deviceUdn, "old-obj")
        save(store, oldKey, null)
        index.records[oldKey] = index.records[oldKey]!!.copy(identity = oldIdentity)

        val rebuilt = identity(objectId = "new-obj")
        assertEquals(oldKey, store.resolveMediaKey(rebuilt))

        val changed = identity(objectId = "new-obj", fileName = "different.mp4")
        assertEquals(
            CoverIdentityPolicy.primaryKey(changed.deviceUdn, changed.objectId),
            store.resolveMediaKey(changed),
        )
    }
}
