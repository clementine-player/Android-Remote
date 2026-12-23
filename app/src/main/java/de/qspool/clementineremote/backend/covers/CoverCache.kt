package de.qspool.clementineremote.backend.covers

import android.util.Log
import androidx.annotation.WorkerThread
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Covers Clementine sent, kept in a folder of their own so they show at once the next time. The
 * ones not used for longest go when they take more than [limit] bytes. Not thread-safe.
 */
@WorkerThread
internal class CoverCache(private val folder: () -> File, private val limit: Long = 20_000_000) {
    /** A cover's image, and what Clementine calls it, to ask whether it has changed. */
    class Cover(val hash: String, val data: ByteArray)

    /** How much the folder holds, once it's been counted. */
    private var size: Long? = null

    /** The cover of [songUrl], in the library of the Clementine called [serverId]. */
    fun cover(songUrl: String, serverId: String): Cover? {
        val file = file(songUrl, serverId)
        if (!file.exists()) return null
        return try {
            val cover = DataInputStream(file.inputStream().buffered()).use { Cover(it.readUTF(), it.readBytes()) }
            file.setLastModified(System.currentTimeMillis())
            cover
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't read a cover", e)
            null
        }
    }

    fun store(cover: Cover, songUrl: String, serverId: String) {
        val file = file(songUrl, serverId)
        val partial = File(file.path + ".part")
        try {
            folder().mkdirs()
            DataOutputStream(partial.outputStream().buffered()).use {
                it.writeUTF(cover.hash)
                it.write(cover.data)
            }
            if (!partial.renameTo(file)) throw IOException("Couldn't rename $partial")
        } catch (e: IOException) {
            // Such as without space for it: it's asked for again another time.
            Log.w(TAG, "Couldn't keep a cover", e)
            partial.delete()
            return
        }
        // Counts one that's replaced twice, until the next trim.
        size = size?.plus(file.length())
        trim()
    }

    fun contains(songUrl: String, serverId: String): Boolean = file(songUrl, serverId).exists()

    fun remove(songUrl: String, serverId: String) {
        val file = file(songUrl, serverId)
        val length = file.length()
        if (file.delete()) {
            size = size?.let { (it - length).coerceAtLeast(0) }
        }
    }

    private fun file(songUrl: String, serverId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest("$serverId\n$songUrl".toByteArray())
        return File(folder(), digest.joinToString("") { "%02x".format(it) })
    }

    private fun trim() {
        if (size?.let { it <= limit } == true) return
        val files = folder().listFiles().orEmpty()
        var total = files.sumOf { it.length() }
        if (total > limit) {
            // Read once: sorting by a time that changes meanwhile would fail.
            for ((file, _) in files.map { it to it.lastModified() }.sortedBy { it.second }) {
                // Leaves some room, so the next cover doesn't need another trim.
                if (total <= limit * 9 / 10) break
                total -= file.length()
                file.delete()
            }
        }
        size = total
    }

    private companion object {
        const val TAG = "CoverCache"
    }
}
