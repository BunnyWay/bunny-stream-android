package net.bunny.bunnystreamplayer.cmcd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** RFC 8941 serialization of CMCD payloads by [CmcdEncoder]. */
class CmcdEncoderTest {

    @Test
    fun `members are sorted by key and comma joined`() {
        val encoded = CmcdEncoder.encode(
            mapOf(
                "sid" to CmcdValue.Str("s"),
                "bl" to CmcdValue.Integer(100),
                "ot" to CmcdValue.Token("v"),
            ),
        )
        assertEquals("bl=100,ot=v,sid=\"s\"", encoded)
    }

    @Test
    fun `a true flag is the bare key and a false flag is left out`() {
        val encoded = CmcdEncoder.encode(
            mapOf("su" to CmcdValue.Flag(true), "bs" to CmcdValue.Flag(false)),
        )
        assertEquals("su", encoded)
    }

    @Test
    fun `strings are quoted with backslash and quote escaped`() {
        assertEquals("\"a\\\"b\\\\c\"", CmcdEncoder.serialize(CmcdValue.Str("a\"b\\c")))
    }

    @Test
    fun `strings outside printable ASCII are not representable`() {
        assertNull(CmcdEncoder.serialize(CmcdValue.Str("zażółć")))
        assertNull(CmcdEncoder.serialize(CmcdValue.Str("tab\there")))
    }

    @Test
    fun `tokens must start with a letter or star`() {
        assertEquals("ps", CmcdEncoder.serialize(CmcdValue.Token("ps")))
        assertEquals("text/plain", CmcdEncoder.serialize(CmcdValue.Token("text/plain")))
        assertNull(CmcdEncoder.serialize(CmcdValue.Token("1abc")))
        assertNull(CmcdEncoder.serialize(CmcdValue.Token("")))
    }

    @Test
    fun `integers are limited to 15 digits`() {
        assertEquals("-42", CmcdEncoder.serialize(CmcdValue.Integer(-42)))
        assertEquals("999999999999999", CmcdEncoder.serialize(CmcdValue.Integer(999_999_999_999_999)))
        assertNull(CmcdEncoder.serialize(CmcdValue.Integer(1_000_000_000_000_000)))
    }

    @Test
    fun `decimals keep at most three fractional digits rounded half to even`() {
        assertEquals("2.0", CmcdEncoder.serialize(CmcdValue.Decimal(2.0)))
        assertEquals("1.5", CmcdEncoder.serialize(CmcdValue.Decimal(1.5)))
        assertEquals("0.123", CmcdEncoder.serialize(CmcdValue.Decimal(0.1234)))
        // Exact binary halves, so half-to-even is what decides: 0.0625 -> 0.062, 0.1875 -> 0.188.
        assertEquals("0.062", CmcdEncoder.serialize(CmcdValue.Decimal(0.0625)))
        assertEquals("0.188", CmcdEncoder.serialize(CmcdValue.Decimal(0.1875)))
        assertNull(CmcdEncoder.serialize(CmcdValue.Decimal(Double.NaN)))
        assertNull(CmcdEncoder.serialize(CmcdValue.Decimal(1e12)))
    }

    @Test
    fun `inner lists are space separated in parentheses`() {
        val list = CmcdValue.InnerList(listOf(CmcdValue.Str("a"), CmcdValue.Token("b"), CmcdValue.Integer(3)))
        assertEquals("(\"a\" b 3)", CmcdEncoder.serialize(list))
        assertEquals("nor=(\"a\" b 3)", CmcdEncoder.encode(mapOf("nor" to list)))
    }

    @Test
    fun `nested inner lists are not representable`() {
        val nested = CmcdValue.InnerList(listOf(CmcdValue.InnerList(emptyList())))
        assertNull(CmcdEncoder.serialize(nested))
    }

    @Test
    fun `members RFC 8941 cannot represent are dropped instead of failing the payload`() {
        val encoded = CmcdEncoder.encode(
            mapOf(
                "cid" to CmcdValue.Str("zażółć"),
                "Bad" to CmcdValue.Integer(1),
                "ot" to CmcdValue.Token("m"),
            ),
        )
        assertEquals("ot=m", encoded)
    }

    @Test
    fun `custom keys with a dash are valid`() {
        assertEquals("com.example-key=1", CmcdEncoder.encode(mapOf("com.example-key" to CmcdValue.Integer(1))))
    }
}
