package net.bunny.bunnystreamplayer.cmcd

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * A CMCD value, typed as an RFC 8941 (Structured Field Values) bare item or inner list. CMCD
 * (CTA-5004) encodes every payload, in request mode and in event mode, as an RFC 8941 dictionary.
 */
internal sealed interface CmcdValue {
    /** sf-string: printable ASCII, serialized in double quotes with `\` and `"` escaped. */
    data class Str(val value: String) : CmcdValue

    /** sf-token: an unquoted identifier such as `h`, `l` or `ps`. */
    data class Token(val value: String) : CmcdValue

    /** sf-integer. CMCD reports durations, bitrates and buffer lengths as integers. */
    data class Integer(val value: Long) : CmcdValue

    /** sf-decimal: at most three fractional digits, rounded half to even. */
    data class Decimal(val value: Double) : CmcdValue

    /**
     * sf-boolean. In a CMCD payload `true` is the bare key (`su`) and `false` is left out: CTA-5004
     * says a false flag must not be sent.
     */
    data class Flag(val value: Boolean) : CmcdValue

    /** inner-list of bare items, such as `("a" "b")`. */
    data class InnerList(val items: List<CmcdValue>) : CmcdValue
}

/**
 * Serializes CMCD payloads as RFC 8941 dictionaries: members sorted by key and joined with `,`,
 * a `true` flag written as the bare key, a `false` flag left out.
 *
 * A member whose key or value RFC 8941 cannot represent (a string with a non-ASCII character, an
 * integer past 15 digits, an inner list holding an inner list) is dropped instead of failing the
 * whole payload. The encoder runs on ExoPlayer's loader threads, and telemetry must never fail a
 * media request.
 */
internal object CmcdEncoder {

    fun encode(members: Map<String, CmcdValue>): String =
        members.entries
            .sortedBy { it.key }
            .mapNotNull { (key, value) -> member(key, value) }
            .joinToString(",")

    private fun member(key: String, value: CmcdValue): String? {
        if (!isValidKey(key)) return null
        if (value is CmcdValue.Flag) return if (value.value) key else null
        val serialized = serialize(value) ?: return null
        return "$key=$serialized"
    }

    /** RFC 8941 section 4.1.1.2 (inner list) and 4.1.3 (bare item); null when not representable. */
    internal fun serialize(value: CmcdValue): String? = when (value) {
        is CmcdValue.Str -> string(value.value)
        is CmcdValue.Token -> value.value.takeIf(::isValidToken)
        is CmcdValue.Integer -> value.value.takeIf { it in -MAX_INTEGER..MAX_INTEGER }?.toString()
        is CmcdValue.Decimal -> decimal(value.value)
        is CmcdValue.Flag -> if (value.value) "?1" else "?0"
        is CmcdValue.InnerList -> {
            val items = value.items.map { item ->
                if (item is CmcdValue.InnerList) return null
                serialize(item) ?: return null
            }
            items.joinToString(" ", prefix = "(", postfix = ")")
        }
    }

    private fun string(value: String): String? {
        if (value.any { it.code !in PRINTABLE_ASCII }) return null
        return buildString(value.length + 2) {
            append('"')
            for (c in value) {
                if (c == '\\' || c == '"') append('\\')
                append(c)
            }
            append('"')
        }
    }

    private fun decimal(value: Double): String? {
        if (value.isNaN() || value.isInfinite()) return null
        val rounded = BigDecimal(value).setScale(DECIMAL_DIGITS, RoundingMode.HALF_EVEN)
        if (rounded.abs() >= MAX_DECIMAL_INTEGER_PART) return null
        val stripped = rounded.stripTrailingZeros()
        // At least one fractional digit: 2 is written `2.0`.
        return if (stripped.scale() <= 0) stripped.setScale(1).toPlainString() else stripped.toPlainString()
    }

    private fun isValidKey(key: String): Boolean {
        if (key.isEmpty()) return false
        val first = key[0]
        if (first != '*' && first !in 'a'..'z') return false
        return key.all { it in 'a'..'z' || it in '0'..'9' || it in "_-.*" }
    }

    private fun isValidToken(token: String): Boolean {
        if (token.isEmpty()) return false
        val first = token[0]
        if (first != '*' && !first.isAsciiLetter()) return false
        return token.all { it.isTchar() || it == ':' || it == '/' }
    }

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

    // RFC 9110 tchar.
    private fun Char.isTchar() = isAsciiLetter() || this in '0'..'9' || this in "!#$%&'*+-.^_`|~"

    private val PRINTABLE_ASCII = 0x20..0x7E
    private const val MAX_INTEGER = 999_999_999_999_999L
    private const val DECIMAL_DIGITS = 3
    private val MAX_DECIMAL_INTEGER_PART = BigDecimal("1000000000000")
}
