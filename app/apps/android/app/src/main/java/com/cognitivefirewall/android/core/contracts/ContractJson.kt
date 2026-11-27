@file:OptIn(ExperimentalSerializationApi::class)

package com.cognitivefirewall.android.core.contracts

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.serializer

/**
 * The one Json configuration for our own protocol (device <-> research proxy, persisted settings,
 * shared conformance vectors). Chosen so encoded output is byte-compatible with the TypeScript
 * reference (`JSON.stringify` of a zod-parsed value):
 *
 * - `classDiscriminator = "type"`: events/effects are `{"type":"APP_LAUNCHED",...}`, type first.
 * - `ignoreUnknownKeys = false`: like zod `.strict()`; an unknown key is an error, never ignored, so
 *   a payload cannot smuggle extra fields (e.g. a raw frame) through a typed boundary.
 * - `explicitNulls = true`: required nullable fields (`T | null` in TS) are always emitted, even when null.
 * - `encodeDefaults = false`: optional fields (`T?` in TS, declared `= null` here) are omitted when null,
 *   exactly like TS `undefined`. Required fields therefore never declare a default in this package
 *   (or use `@EncodeDefault(ALWAYS)`), otherwise they would disappear from the wire.
 * - Doubles use [JsNumberSerializer] so `1.0` is written as `1`, as JavaScript does.
 *
 * Keys are emitted in constructor declaration order, which mirrors the zod schema declaration order.
 */
object ContractJson {
    val json: Json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = false
        explicitNulls = true
        encodeDefaults = false
        isLenient = false
        coerceInputValues = false
        allowSpecialFloatingPointValues = false
        allowStructuredMapKeys = false
        prettyPrint = false
    }

    /** Decodes with [json] and then runs [validate]; throws [ContractViolationException] on any issue. */
    fun <T> decodeValidated(serializer: KSerializer<T>, text: String, validate: (T) -> List<ContractIssue>): T {
        val value = json.decodeFromString(serializer, text)
        requireValid(validate(value))
        return value
    }
}

/** The protocol string of an enum constant (its @SerialName). */
fun <T : Enum<T>> T.wireName(serializer: KSerializer<T>): String = serializer.descriptor.getElementName(ordinal)

/** The protocol string of an enum constant (its @SerialName). */
inline fun <reified T : Enum<T>> T.wireName(): String = wireName(serializer<T>())

/**
 * Serializes a Double exactly like JavaScript `Number.prototype.toString` / `JSON.stringify`
 * (`1` not `1.0`, `1.5e-7` not `1.5E-7`, `1e+21`). Decoding accepts any JSON number.
 * Non-finite values cannot be encoded (JSON has no NaN/Infinity; JS would write `null`), so they
 * throw — contract validators reject NaN before encoding anyway.
 */
object JsNumberSerializer : KSerializer<Double> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("cf.JsNumber", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Double) {
        if (encoder is JsonEncoder && value.isFinite()) {
            encoder.encodeJsonElement(JsonUnquotedLiteral(formatJsNumber(value)))
        } else {
            encoder.encodeDouble(value)
        }
    }

    override fun deserialize(decoder: Decoder): Double = decoder.decodeDouble()
}

/**
 * ECMAScript Number::toString(10): the fewest significant digits that round-trip, choosing the
 * candidate closest to the exact binary value (ties: even last digit). Computed here with BigDecimal
 * instead of `Double.toString`, which is not always shortest before JDK 19 (e.g. JDK 17 prints
 * 1.25e22 as `1.2499999999999999E22`) and whose behavior on ART is not pinned.
 */
fun formatJsNumber(value: Double): String {
    require(value.isFinite()) { "non-finite numbers have no JSON representation" }
    if (value == 0.0) return "0" // also -0.0: JSON.stringify(-0) === "0"
    val decimal = shortestRoundTripDecimal(abs(value)).stripTrailingZeros()
    val digits = decimal.unscaledValue().abs().toString()
    val k = digits.length
    val n = k - decimal.scale() // value = 0.d1d2…dk × 10^n
    val body = when {
        n in k..21 -> digits + "0".repeat(n - k)
        n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
        n in -5..0 -> "0." + "0".repeat(-n) + digits
        else -> {
            val e = n - 1
            val exponent = if (e >= 0) "+$e" else "$e"
            if (k == 1) "${digits}e$exponent" else "${digits[0]}.${digits.substring(1)}e$exponent"
        }
    }
    return if (value < 0) "-$body" else body
}

/** Shortest decimal that parses back to [positive]; among equally short ones the closest, ties to even. */
private fun shortestRoundTripDecimal(positive: Double): BigDecimal {
    val exact = BigDecimal(positive)
    for (precision in 1..17) {
        val lo = exact.round(MathContext(precision, RoundingMode.FLOOR))
        val hi = exact.round(MathContext(precision, RoundingMode.CEILING))
        val loOk = lo.toDouble() == positive
        val hiOk = hi.toDouble() == positive
        if (loOk && hiOk) {
            if (lo.compareTo(hi) == 0) return lo
            val cmp = exact.subtract(lo).compareTo(hi.subtract(exact))
            return when {
                cmp < 0 -> lo
                cmp > 0 -> hi
                else -> if (lo.unscaledValue().testBit(0)) hi else lo
            }
        }
        if (loOk) return lo
        if (hiOk) return hi
    }
    return BigDecimal(positive.toString()) // unreachable: 17 significant digits always round-trip
}
