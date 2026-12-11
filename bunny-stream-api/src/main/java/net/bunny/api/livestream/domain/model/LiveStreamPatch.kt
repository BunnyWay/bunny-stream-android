package net.bunny.api.livestream.domain.model

/**
 * A partial update of a live stream, for
 * [net.bunny.api.livestream.domain.LiveStreamRepository.updateLiveStream].
 *
 * Each field is in one of three states:
 *
 *  * not set: left as stored;
 *  * set to a value: changed;
 *  * set to `null` (only the fields that take `String?` or `List?`): removed.
 *
 * ```kotlin
 * val patch = LiveStreamPatch {
 *     scheduledEndTime("2026-12-05T20:00:00Z") // move the end
 *     scheduledStartTime(null)                // stop auto-starting
 *     description(null)                       // clear the description
 * }
 * ```
 *
 * Server rules worth knowing:
 *
 *  * While the stream is `RUNNING` only [Builder.title], [Builder.description] and
 *    [Builder.scheduledEndTime] can change. Removing the end time does not stop the stream.
 *  * [Builder.streamType] can change only before the stream has ever started and while no
 *    publisher is connected. Switching to [LiveStreamType.CHANNEL] needs `recordVod(false)` in the
 *    same patch if the stream records a VOD.
 *  * A new or moved end must be in the future and after the start. A [LiveStreamType.EVENT] with
 *    both times may span at most 12 hours.
 *  * Removing the start also turns the countdown off; setting `enableCountdown(true)` in the same
 *    patch is refused.
 *
 * A refused patch comes back as [net.bunny.api.error.BunnyError.Http] with status 400 and the
 * server's reason as its message, and changes nothing.
 */
class LiveStreamPatch private constructor(
    /** JSON property name to value, in the order they were set; a `null` value removes. */
    internal val fields: Map<String, Any?>,
) {
    /** True when nothing is set. Sending an empty patch returns the stream unchanged. */
    val isEmpty: Boolean get() = fields.isEmpty()

    override fun equals(other: Any?): Boolean = other is LiveStreamPatch && other.fields == fields

    override fun hashCode(): Int = fields.hashCode()

    override fun toString(): String = "LiveStreamPatch($fields)"

    /** Builds a [LiveStreamPatch]. Calling a setter twice keeps the last value. */
    class Builder {
        private val fields = LinkedHashMap<String, Any?>()

        /** The title. Cannot be removed or blank. */
        fun title(value: String): Builder = put("title", value)

        /** The description; `null` clears it. */
        fun description(value: String?): Builder = put("description", value)

        /** The collection; `null` takes the stream out of its collection. */
        fun collectionId(value: String?): Builder = put("collectionId", value)

        fun isPublic(value: Boolean): Builder = put("public", value)

        fun dvrEnabled(value: Boolean): Builder = put("dvrEnabled", value)

        fun dvrWindowSeconds(value: Int): Builder = put("dvrWindowSeconds", value)

        /** Record a VOD. Not allowed for a [LiveStreamType.CHANNEL]. */
        fun recordVod(value: Boolean): Builder = put("recordVod", value)

        /** Event or 24/7 channel; only before the stream has ever started. */
        fun streamType(value: LiveStreamType): Builder = put("streamType", value)

        /** Start as soon as the encoder sends media. Cannot change while the stream is running. */
        fun autoStartOnIngestDetected(value: Boolean): Builder = put("autoStartOnIngestDetected", value)

        /**
         * The scheduled start (UTC ISO 8601); `null` removes it, so the stream is no longer
         * started automatically. Only while the stream is not running.
         */
        fun scheduledStartTime(value: String?): Builder = put("scheduledStartTime", value)

        /**
         * When the stream stops by itself (UTC ISO 8601); `null` removes it. Works while the
         * stream is running.
         */
        fun scheduledEndTime(value: String?): Builder = put("scheduledEndTime", value)

        fun enableCountdown(value: Boolean): Builder = put("enableCountdown", value)

        /** The trailer played before the stream starts; `null` removes it. */
        fun preStreamTrailerVideoId(value: String?): Builder = put("preStreamTrailerVideoId", value)

        /** The outputs the stream is forwarded to (up to 4), replacing the stored ones; `null` removes them all. */
        fun outputs(value: List<RtmpOutput>?): Builder = put("outputs", value?.toList())

        fun build(): LiveStreamPatch = LiveStreamPatch(LinkedHashMap(fields))

        private fun put(name: String, value: Any?): Builder = apply { fields[name] = value }
    }

    companion object {
        /** Builds a patch with [block]: `LiveStreamPatch { title("New title") }`. */
        operator fun invoke(block: Builder.() -> Unit): LiveStreamPatch = Builder().apply(block).build()

        /**
         * The patch a [LiveStreamCreateRequest] stood for on the old `PUT` update: every non-null
         * field is set, nothing is removed.
         */
        internal fun from(request: LiveStreamCreateRequest): LiveStreamPatch = LiveStreamPatch {
            request.title?.let { title(it) }
            request.description?.let { description(it) }
            request.collectionId?.let { collectionId(it) }
            request.isPublic?.let { isPublic(it) }
            request.scheduledStartTime?.let { scheduledStartTime(it) }
            request.scheduledEndTime?.let { scheduledEndTime(it) }
            request.dvrEnabled?.let { dvrEnabled(it) }
            request.dvrWindowSeconds?.let { dvrWindowSeconds(it) }
            request.recordVod?.let { recordVod(it) }
            request.enableCountdown?.let { enableCountdown(it) }
            request.preStreamTrailerVideoId?.let { preStreamTrailerVideoId(it) }
            request.rtmpOutputs?.let { outputs(it) }
            request.streamType?.let { streamType(it) }
            request.autoStartOnIngestDetected?.let { autoStartOnIngestDetected(it) }
        }
    }
}
