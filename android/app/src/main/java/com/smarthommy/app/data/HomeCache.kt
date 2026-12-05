package com.smarthommy.app.data

import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.IntegrationStatusBrief
import com.smarthommy.app.data.model.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

/** The home as it last was, kept on the phone so the app opens with something to show, also without a connection. */
@Serializable
data class HomeSnapshot(
    /** Epoch milliseconds when the server last confirmed this. */
    val savedAt: Long,
    val rooms: List<Room>,
    val devices: List<Device>,
    val integrations: List<IntegrationStatusBrief> = emptyList(),
)

interface HomeCache {
    suspend fun read(): HomeSnapshot?
    suspend fun write(snapshot: HomeSnapshot)
    suspend fun clear()
}

object NoHomeCache : HomeCache {
    override suspend fun read(): HomeSnapshot? = null
    override suspend fun write(snapshot: HomeSnapshot) = Unit
    override suspend fun clear() = Unit
}

/** One JSON file in the app's private storage, replaced whole so a crash mid-write can't leave half a file. */
class FileHomeCache(private val file: File, private val onChange: suspend () -> Unit = {}) : HomeCache {
    @Volatile private var memory: HomeSnapshot? = null

    override suspend fun read(): HomeSnapshot? = memory ?: withContext(Dispatchers.IO) {
        // A file from an older app version that no longer reads is just ignored.
        runCatching { AppJson.decodeFromString(HomeSnapshot.serializer(), file.readText()) }.getOrNull()
    }?.also { memory = it }

    override suspend fun write(snapshot: HomeSnapshot) {
        memory = snapshot
        withContext(Dispatchers.IO) {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(AppJson.encodeToString(HomeSnapshot.serializer(), snapshot))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
        onChange()
    }

    override suspend fun clear() {
        memory = null
        withContext(Dispatchers.IO) { file.delete() }
        onChange()
    }
}
