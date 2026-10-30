package com.aurocopilot.agent.respond

import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value

/**
 * ADR-113 (U1): how a capability and its value are SAID to the driver, in the three shipped registers.
 * Before this table every reply was built from the capability id ("Done — hvac power control set to
 * true"), which leaked raw ids and true/false into English and Urdu alike.
 *
 * A closed table, not model output: the names, units and on/off words below are the only driver-facing
 * forms. A capability missing from it is named by a generic phrase in the Urdu registers (never its id),
 * and by its id in words in English — the historical form, kept only for capabilities no sentence here
 * covers yet.
 */
object CapabilityWording {

    /** One capability's spoken forms. [unit] is register-neutral (a symbol), or null. */
    private data class Entry(val en: String, val romanUr: String, val urdu: String, val unit: String? = null)

    private val ENTRIES: Map<String, Entry> = mapOf(
        "HVAC_TEMPERATURE_CONTROL" to Entry("the temperature", "temperature", "درجہ حرارت", "°C"),
        "HVAC_TEMPERATURE_CURRENT" to Entry("the cabin temperature", "cabin ka temperature", "کیبن کا درجہ حرارت", "°C"),
        "HVAC_POWER_CONTROL" to Entry("climate", "AC", "اے سی"),
        "HVAC_FAN_CONTROL" to Entry("fan speed", "fan speed", "پنکھے کی رفتار"),
        "AUDIO_VOLUME_CONTROL" to Entry("volume", "volume", "آواز"),
        "ENV_OUTSIDE_TEMPERATURE" to Entry("the outside temperature", "bahar ka temperature", "باہر کا درجہ حرارت", "°C"),
        "VEHICLE_SPEED" to Entry("speed", "speed", "رفتار", "m/s"),
        "FUEL_LEVEL" to Entry("fuel level", "fuel level", "ایندھن کی سطح"),
    )

    /** The capability's name as a driver says it; never the raw id in the Urdu registers. */
    fun name(capabilityId: String, register: Language): String {
        val entry = ENTRIES[capabilityId]
        return when (register) {
            Language.ROMAN_UR, Language.MIXED -> entry?.romanUr ?: "ye setting"
            Language.UR_SCRIPT -> entry?.urdu ?: "یہ سیٹنگ"
            Language.EN -> entry?.en ?: capabilityId.lowercase().replace('_', ' ')
        }
    }

    /**
     * The value as it is said: a whole number without ".0", one decimal otherwise, followed by the
     * capability's unit ([sourceUnit] — the capability's own, ADR-109 — wins over the table's);
     * on/off as words; never "true"/"false".
     */
    fun value(capabilityId: String, value: Value, register: Language, sourceUnit: String? = null): String = when (value) {
        is Value.NumberValue -> {
            val n = value.v
            val number = if (n % 1.0 == 0.0) n.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, n)
            val unit = sourceUnit ?: ENTRIES[capabilityId]?.unit
            if (unit == null) number else "$number $unit"
        }
        is Value.BooleanValue -> onOff(value.v, register)
        is Value.StringValue -> value.v
        is Value.NullValue -> when (register) {
            Language.ROMAN_UR, Language.MIXED -> "maloom nahi"
            Language.UR_SCRIPT -> "معلوم نہیں"
            Language.EN -> "unknown"
        }
    }

    /** The value with no register (the badge: units and digits only). Booleans have no neutral form. */
    fun neutralValue(capabilityId: String?, value: Value): String? = when (value) {
        is Value.NumberValue -> value(capabilityId.orEmpty(), value, Language.EN)
        is Value.StringValue -> value.v
        is Value.BooleanValue, is Value.NullValue -> null
    }

    fun onOff(on: Boolean, register: Language): String = when (register) {
        Language.ROMAN_UR, Language.MIXED -> if (on) "on" else "band"
        Language.UR_SCRIPT -> if (on) "آن" else "بند"
        Language.EN -> if (on) "on" else "off"
    }

    /**
     * The verified-success sentence body (after the register's "Done — " prefix):
     * "climate is on", "the temperature is set to 22 °C".
     */
    fun verifiedBody(capabilityId: String, observed: Value, register: Language): String {
        val name = name(capabilityId, register)
        val said = value(capabilityId, observed, register)
        val isSwitch = observed is Value.BooleanValue
        return when (register) {
            Language.ROMAN_UR, Language.MIXED -> if (isSwitch) "$name $said hai" else "$name $said par set hai"
            Language.UR_SCRIPT -> if (isSwitch) "$name $said ہے" else "$name $said پر ہے"
            Language.EN -> if (isSwitch) "$name is $said" else "$name is set to $said"
        }
    }

    /** The CLOSE_MATCH caveat (Phase 0.3 §15.5), in the register — never English inside Urdu. */
    fun closeCaveat(capabilityId: String, requested: Value, register: Language): String {
        val said = value(capabilityId, requested, register)
        return when (register) {
            Language.ROMAN_UR, Language.MIXED -> " — aap ke kahe hue $said ke qareeb"
            Language.UR_SCRIPT -> " — آپ کے کہے ہوئے $said کے قریب"
            Language.EN -> " — close to your requested $said"
        }
    }

    /** One member of a read-out: "the temperature 22 °C". */
    fun readItem(capabilityId: String, value: Value, register: Language, sourceUnit: String? = null): String =
        "${name(capabilityId, register)} ${value(capabilityId, value, register, sourceUnit)}"
}
