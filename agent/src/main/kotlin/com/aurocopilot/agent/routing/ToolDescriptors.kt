package com.aurocopilot.agent.routing

/**
 * ADR-129: what each catalog tool is about, in the three registers, for retrieval and for MCP discovery.
 * The frozen [com.aurocopilot.domain.Tool] shape has no description, and this table adds none to it: it
 * sits beside the catalog, and it grants nothing. A word here can only make the model run on a sentence.
 *
 * [terms] are the "documents" [ToolRetriever] fits over, so they hold only words that NAME a device or a
 * reading, or say how to change one. Deliberately absent: command verbs and fillers ("set", "turn", "kar",
 * "do", "on", "off", "up", "down"). They appear in sentences about things the car cannot do ("turn on the
 * lights", "roll down the windows"), and a shared verb would turn those into matches. Not native-reviewed.
 *
 * The change words ("kam", "tez", "cooler") stay listed on purpose: "thoda kam kar do" must reach the
 * model and the write-grounding rule, which ask what to change, instead of hearing "I can't do that".
 */
data class ToolDescriptor(val tool: String, val description: String, val terms: List<String>)

object ToolDescriptors {

    private val CHANGE_WORDS = listOf(
        "increase", "decrease", "raise", "reduce", "lower", "higher", "more", "less",
        "barha", "barhao", "badha", "badhao", "ghata", "ghatao", "kam", "zyada", "ziada", "ziyada",
        "بڑھا", "بڑھاؤ", "بڑھائیں", "گھٹا", "گھٹاؤ", "گھٹائیں", "کم", "زیادہ",
    )

    private val CLIMATE_NAMES = listOf(
        "ac", "climate", "hvac", "heater", "heating", "air", "conditioner",
        "اے", "سی", "اےسی", "ہیٹر", "کلائمیٹ",
    )

    private val TEMPERATURE_NAMES = listOf(
        "temperature", "temp", "temprature", "temperture", "degree", "degrees", "celsius",
        "darja", "darjah", "hararat", "degri",
        "درجہ", "حرارت", "ڈگری", "دگری", "ٹمپریچر", "تمپریچر", "تمپریٹر", "ٹیمپریٹر",
    )

    private val FAN_NAMES = listOf(
        "fan", "fans", "blower", "pankha", "pankhe", "pankhay", "پنکھا", "پنکھے", "فین", "فن", "بلوئر", "بلوور",
    )

    private val AUDIO_NAMES = listOf(
        "volume", "audio", "sound", "music", "awaz", "awaaz", "aawaz", "gaana", "gana",
        "آواز", "والیوم", "آڈیو", "گانا", "موسیقی",
    )

    private val STATE_WORDS = listOf("state", "status", "condition", "halat", "haal", "حالت", "سٹیٹس", "اسٹیٹس")

    private val VEHICLE_NAMES = listOf("vehicle", "car", "gari", "gaari", "گاڑی")

    val ALL: List<ToolDescriptor> = listOf(
        ToolDescriptor(
            tool = "get_vehicle_capabilities",
            description = "Lists what this vehicle can report and control. Read-only.",
            terms = VEHICLE_NAMES + listOf(
                "capability", "capabilities", "feature", "features", "control", "controls", "support", "supports",
                "supported", "function", "functions", "sakti", "sakta", "sakte",
                "صلاحیت", "صلاحیتیں", "فیچر", "کنٹرول", "سکتی", "سکتا", "سکتے",
            ),
        ),
        ToolDescriptor(
            tool = "get_vehicle_state",
            description = "Reads the current state of every readable vehicle signal. Read-only.",
            terms = VEHICLE_NAMES + STATE_WORDS + listOf(
                "overview", "fuel", "petrol", "battery", "odometer", "gear", "engine", "rpm", "range", "speed",
                "tire", "tyre", "tires", "tyres", "coolant",
                "پیٹرول", "ایندھن", "بیٹری", "گیئر", "انجن", "رفتار", "سپیڈ", "اسپیڈ",
            ),
        ),
        ToolDescriptor(
            tool = "get_hvac_state",
            description = "Reads the current climate settings: temperature, fan and power. Read-only.",
            terms = CLIMATE_NAMES + TEMPERATURE_NAMES + FAN_NAMES + STATE_WORDS + listOf("setting", "settings"),
        ),
        ToolDescriptor(
            tool = "get_audio_state",
            description = "Reads the current audio settings, including the volume. Read-only.",
            terms = AUDIO_NAMES + STATE_WORDS + listOf("level"),
        ),
        ToolDescriptor(
            tool = "set_hvac_temperature",
            description = "Sets the cabin temperature, 16 to 30 degrees Celsius. Needs the driver's confirmation; verified by readback.",
            terms = TEMPERATURE_NAMES + CLIMATE_NAMES + CHANGE_WORDS + listOf(
                "cold", "hot", "warm", "cool", "warmer", "cooler", "hotter", "colder",
                "garam", "garmi", "thanda", "thandi", "thand", "sardi",
                "گرم", "گرمی", "ٹھنڈا", "ٹھنڈی", "سردی",
            ),
        ),
        ToolDescriptor(
            tool = "set_hvac_power",
            description = "Switches the climate system on or off. Needs the driver's confirmation; verified by readback.",
            terms = CLIMATE_NAMES + listOf(
                "power", "band", "bandh", "bund", "chalao", "chala", "chalu", "lagao", "laga", "kholo",
                "start", "stop", "switch", "enable", "disable", "shut",
                "پاور", "بند", "چلا", "چلاؤ", "چالو", "لگا", "لگاؤ", "آن", "آف",
            ),
        ),
        ToolDescriptor(
            tool = "set_fan_speed",
            description = "Sets the fan speed, 0 to 7. Needs the driver's confirmation; verified by readback.",
            terms = FAN_NAMES + CHANGE_WORDS + listOf(
                "speed", "level", "raftar", "raftaar", "faster", "slower", "tez", "tezz", "ahista", "aahista",
                "dheema", "dheemi", "hawa", "hava",
                "رفتار", "سپیڈ", "اسپیڈ", "ہوا", "تیز", "آہستہ", "دھیما", "دھیمی",
            ),
        ),
        ToolDescriptor(
            tool = "set_audio_volume",
            description = "Sets the audio volume, 0 to 100. Needs the driver's confirmation; verified by readback.",
            terms = AUDIO_NAMES + CHANGE_WORDS + listOf(
                "louder", "quieter", "softer", "loud", "quiet", "mute", "silent", "khamosh",
                "خاموش", "میوٹ",
            ),
        ),
        ToolDescriptor(
            tool = "query_vehicle_analytics",
            description = "Answers a closed question about trips, driving score, efficiency or vehicle health. Read-only.",
            terms = listOf(
                "trip", "trips", "safar", "average", "avg", "score", "driving", "efficiency", "mileage", "economy",
                "distance", "trend", "health", "rpm", "speed", "last", "pichle", "pichla", "history", "summary",
                "drive", "drove", "far", "week", "hafta", "hafte",
                "سفر", "اوسط", "اسکور", "سکور", "ڈرائیونگ", "فاصلہ", "صحت", "رفتار", "پچھلے", "پچھلا", "ہفتے",
            ),
        ),
    )

    private val BY_TOOL: Map<String, ToolDescriptor> = ALL.associateBy { it.tool }

    fun of(tool: String): ToolDescriptor? = BY_TOOL[tool]
}
