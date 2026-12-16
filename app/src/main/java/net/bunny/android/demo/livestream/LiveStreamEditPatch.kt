package net.bunny.android.demo.livestream

import net.bunny.api.livestream.domain.model.LiveStream
import net.bunny.api.livestream.domain.model.LiveStreamCreateRequest
import net.bunny.api.livestream.domain.model.LiveStreamPatch
import net.bunny.api.livestream.domain.model.RtmpOutput
import net.bunny.api.model.LiveStreamStatus
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/** How much of an existing stream the API lets change right now. */
internal enum class EditLock {
    /** Not started and no encoder connected: everything can change. */
    NONE,

    /** An encoder is connected but the stream has not started: the type, DVR, recording and outputs are fixed. */
    ENCODER_CONNECTED,

    /** The stream is live: only the title, description and end time can change. */
    RUNNING,
}

/**
 * The lock for [stream]. [encoderConnected] comes from the ingest status, null until it has been
 * read. A `PREVIEW` stream always counts as connected, as it does for the type: that status means an
 * encoder publishes to a stream that has not started, and the ingest status can lag behind. The
 * ingest status only adds the cases the status does not show, such as an encoder publishing early
 * to a scheduled stream.
 */
internal fun editLock(stream: LiveStream?, encoderConnected: Boolean?): EditLock = when {
    stream?.status == LiveStreamStatus.RUNNING -> EditLock.RUNNING
    encoderConnected == true || stream?.status == LiveStreamStatus.PREVIEW -> EditLock.ENCODER_CONNECTED
    else -> EditLock.NONE
}

/**
 * The patch that turns [stored] into what the editor's [form] shows.
 *
 * Only changed fields are sent, and a field the form emptied is removed (a description, the end
 * time, the scheduled start, the trailer, the outputs). Leaving unchanged fields out matters: while
 * a stream is running the API refuses a change to anything but the title, description and end
 * time, so resending, say, the stored start would fail the whole save.
 *
 * Under a [lock] the fields it fixes are not sent at all. The form locks them then, but the stream
 * may have gone live, or an encoder may have connected, after the user changed something else.
 */
internal fun editPatch(stored: LiveStream, form: LiveStreamCreateRequest, lock: EditLock = EditLock.NONE): LiveStreamPatch =
    LiveStreamPatch {
        form.title?.takeIf { it != stored.title }?.let { title(it) }
        if (form.description != stored.description.nullIfBlank()) description(form.description)
        if (!sameInstant(form.scheduledEndTime, stored.scheduledEndTime)) scheduledEndTime(form.scheduledEndTime)
        if (lock != EditLock.RUNNING) notWhileRunning(stored, form)
        if (lock == EditLock.NONE) notWhileEncoderConnected(stored, form)
    }

/** The fields the API only lets change while the stream is not running. */
private fun LiveStreamPatch.Builder.notWhileRunning(stored: LiveStream, form: LiveStreamCreateRequest) {
    if (form.collectionId != stored.collectionId.nullIfBlank()) collectionId(form.collectionId)
    form.isPublic?.takeIf { it != stored.isPublic }?.let { isPublic(it) }
    // Older streams come back without the flag; the editor shows that as off, so off is no change.
    form.autoStartOnIngestDetected?.takeIf { it != (stored.autoStartOnIngestDetected ?: false) }
        ?.let { autoStartOnIngestDetected(it) }
    if (!sameInstant(form.scheduledStartTime, stored.scheduledStartTime)) scheduledStartTime(form.scheduledStartTime)
    // Removing the start turns the countdown off on the server; sending it with the removal is refused.
    if (form.scheduledStartTime != null) {
        form.enableCountdown?.takeIf { it != (stored.enableCountdown ?: false) }?.let { enableCountdown(it) }
    }
    if (form.preStreamTrailerVideoId != stored.preStreamTrailerVideoId.nullIfBlank()) {
        preStreamTrailerVideoId(form.preStreamTrailerVideoId)
    }
}

/** The fields the API fixes as soon as an encoder connects, before the stream has started too. */
private fun LiveStreamPatch.Builder.notWhileEncoderConnected(stored: LiveStream, form: LiveStreamCreateRequest) {
    form.streamType?.takeIf { it != stored.streamType }?.let { streamType(it) }
    form.recordVod?.takeIf { it != stored.recordVod }?.let { recordVod(it) }
    form.dvrEnabled?.takeIf { it != stored.dvrEnabled }?.let { dvrEnabled(it) }
    form.dvrWindowSeconds?.takeIf { it != stored.dvrWindowSeconds }?.let { dvrWindowSeconds(it) }
    val outputs = form.rtmpOutputs.orEmpty().map { it.asFormShowsIt() }
    if (outputs != stored.rtmpOutputs.realOutputs()) outputs(outputs.ifEmpty { null })
}

/**
 * The outputs the editor shows for [this]: older streams come back with four empty slots
 * (`{"endpoint": null, "streamKey": null}`), which the form drops, so they must not count as a
 * change either.
 */
private fun List<RtmpOutput>.realOutputs(): List<RtmpOutput> =
    filter { !it.endpoint.isNullOrBlank() }.map { it.asFormShowsIt() }

private fun RtmpOutput.asFormShowsIt() = RtmpOutput(endpoint?.trim(), streamKey?.trim().nullIfBlank())

private fun String?.nullIfBlank(): String? = this?.takeIf { it.isNotBlank() }

/**
 * Whether two API times are the same moment. The API answers without an offset
 * (`2026-12-02T16:03:00`, UTC) while the editor writes `…Z`, so plain string comparison would
 * see every stored time as changed.
 */
internal fun sameInstant(a: String?, b: String?): Boolean {
    val left = a.nullIfBlank()
    val right = b.nullIfBlank()
    if (left == null || right == null) return left == right
    val l = parseApiInstant(left)
    val r = parseApiInstant(right)
    return if (l != null && r != null) l == r else left == right
}

private fun parseApiInstant(value: String): Instant? =
    runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) }.getOrNull()
