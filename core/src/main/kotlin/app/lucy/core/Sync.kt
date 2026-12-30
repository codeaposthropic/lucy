package app.lucy.core

import kotlinx.serialization.Serializable
import kotlin.math.min

@Serializable
data class Tombstone(val at: Long, val reason: String)

@Serializable
data class SyncLink(
    val videoId: String,
    val rawTitle: String,
    val channel: String,
    val title: String,
    val artist: String,
    val matchedTrackId: String? = null,
    val coverUrl: String? = null,
    val addedAt: Long,
    val checkedAt: Long,
    /** Set when YouTube says the video is gone. The entry and its matched track always stay. */
    val tombstone: Tombstone? = null,
)

sealed interface Lookup {
    data class Found(val title: String, val channel: String) : Lookup
    data class Failed(val status: Int, val reason: String) : Lookup
}

/** Only a definite answer from YouTube buries a link. Being offline (status 0) never does. */
fun SyncLink.applying(result: Lookup, now: Long): SyncLink = when (result) {
    is Lookup.Found -> copy(rawTitle = result.title, channel = result.channel, checkedAt = now, tombstone = null)
    is Lookup.Failed ->
        if (result.status !in setOf(400, 401, 403, 404, 410)) this
        else copy(checkedAt = now, tombstone = tombstone ?: Tombstone(now, result.reason))
}

enum class JobStage { QUEUED, WRITING, VERIFYING, COMMITTED, FAILED }

/** A simulated transfer. The final file name only ever appears after the size check passes. */
data class SyncJob(val id: String, val name: String, val size: Long, val written: Long = 0, val stage: JobStage = JobStage.QUEUED) {
    val path get() = if (stage == JobStage.COMMITTED) name else "$name.part"

    fun step(bytes: Long, corrupt: Boolean = false): SyncJob = when (stage) {
        JobStage.QUEUED -> copy(stage = JobStage.WRITING)
        JobStage.WRITING -> min(size, written + bytes).let { copy(written = it, stage = if (it >= size) JobStage.VERIFYING else JobStage.WRITING) }
        JobStage.VERIFYING -> copy(stage = if (corrupt || written != size) JobStage.FAILED else JobStage.COMMITTED)
        else -> this
    }
}
