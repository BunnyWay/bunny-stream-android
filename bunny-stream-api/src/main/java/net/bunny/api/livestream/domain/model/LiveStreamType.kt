package net.bunny.api.livestream.domain.model

/**
 * What kind of live stream it is: a one-off [EVENT] or a 24/7 [CHANNEL].
 *
 * | | [EVENT] | [CHANNEL] |
 * |---|---|---|
 * | Publishing duration | Limited | Unlimited |
 * | VOD recording | Allowed | Never (`recordVod = true` is refused) |
 * | Scheduled start and end | At most 12 hours apart | No limit |
 * | Publisher drops | Standard reconnect | Can reconnect with the same key for 12 hours |
 *
 * The type is set on create and can be changed only before the stream has ever started and while
 * no publisher is connected.
 *
 * @property value the number the Stream API uses for this type.
 */
enum class LiveStreamType(val value: Int) {
    /** A one-off broadcast. The default. */
    EVENT(0),

    /** A 24/7 broadcast with no duration limit and no VOD recording. */
    CHANNEL(1),
    ;

    companion object {
        /**
         * The type for an API [value]. Null and values this SDK version does not know map to
         * [EVENT], so a type added later on the server does not break older apps.
         */
        @JvmStatic
        fun fromValue(value: Int?): LiveStreamType = entries.firstOrNull { it.value == value } ?: EVENT
    }
}
