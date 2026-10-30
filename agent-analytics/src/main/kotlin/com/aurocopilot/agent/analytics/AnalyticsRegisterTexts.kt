package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.Language
import com.aurocopilot.domain.analytics.MetricIds

/**
 * Per-register prose for the analytics narrator.
 *
 * The pattern is the one `TurnResponder.RegisterTexts` already uses in `:agent`: a plain data
 * class per register, defaulted so every construction site keeps compiling. Urdu-script
 * wording is AUTHORED, not transliterated — a machine-literal translation of an analytics
 * sentence reads as machine-literal to a Urdu speaker, and this is the surface most likely to
 * be read while driving.
 *
 * ## Every template takes its numbers as arguments
 *
 * No template contains a digit. A number in a reply has to arrive from a function parameter,
 * which makes "the model invented this figure" structurally impossible here even before the
 * narrator's own rule is considered: there is nowhere in this file to put one.
 */
data class AnalyticsRegisterTexts(
    val en: RegisterTexts = RegisterTexts(),
    val romanUr: RegisterTexts = RegisterTexts(
        vehicleStatus = "{summary}. Yeh aapki car ka ab ka hal hai.",
        liveValue = "{label} {value} hai{age}.",
        noLiveMetrics = "Is gaari se abhi koi live signal nahi aa raha.",
        noSuchMetric = "{label} is gaari mein available nahi hai.",
        noValueYet = "{label} ka abhi koi parhne layak value nahi hai.",
        noTrips = "Abhi tak koi mukammal safar record nahi hua.",
        tripSummary = "Aapka {tripName} {clauses}.",
        lastTripNoun = "pichla safar",
        distance = "{value} km",
        duration = "duration",
        averageSpeed = "average speed {value} km/h",
        maxSpeed = "maximum speed {value} km/h",
        score = "driving score {value}",
        noTripsInPeriod = "Is arse mein koi mukammal safar nahi hua.",
        periodSummary = "Is arse mein aapne {clauses} kiya.",
        tripsIdentical = "Dono safar qareeb qareeb ek jaise thay.",
        onlyOneTrip = "Sirf ek safar record hua hai, is liye taqseela mumkin nahi.",
        tripComparison = "Pichle safar ke muqable mein {clauses}.",
        noTrend = "Abhi is signal ka kaafi data nahi hai.",
        trendSummary = "{label} ka {window} mein min {min}{unit}, max {max}{unit}, average {avg}{unit}.",
        noScore = "Abhi tak koi score wala safar nahi hai.",
        scoreWithCoverage = "Aapka driving score {score} hai, {coverage}% tareekon par bana hai.",
        noScoreToExplain = "Abhi kisi score ko samjhana ka data nahi hai.",
        noComponentsToExplain = "Koi score wala component data ke saath nahi mila.",
        scoreExplanation = "Score {score} tha; us par sab se zyada asar {clauses} ka tha.",
        noEfficiency = "Is safar ka fuel ya bijli ka data abhi nahi hai.",
        efficiencySummary = "Efficiency: {clauses}.",
        noHealthData = "Gaari ke data ki koi report abhi nahi hai.",
        healthSummary = "{clauses}. Yeh sirf data ki sehat hai, malfunction ki nahi.",
        freshSignals = "{count} signals fresh hain",
        staleSignals = "{count} purane hain",
        componentPhrase = "{component} {score} tha",
        deltaBetter = "{component} behtar hua ({change}{unit})",
        deltaWorse = "{component} kharab hua ({change}{unit})",
        deltaSame = "{component} taqreeban waisa hi tha",
        durationMinutes = "{value} minute",
        durationHoursMinutes = "{value} ghanta {minutes} minute",
        durationSeconds = "{value} second",
        coverageNote = "poora",
        freshnessNote = ", {age} pehle",
        listSeparator = ", ",
        clauseSeparator = ", aur ",
        simulatedSuffix = " (Yeh simulated data hai, asli gaari ka nahi.)",
        // The trend window is prose, not a number the narrator supplies: leaving it on the
        // English default would drop "30 minutes" into the middle of a Roman-Urdu sentence.
        trendWindow = "30 minute",
        ignitionStates = listOf("ghair mutayyan", "lock", "band", "accessory", "on", "start ho raha hai"),
        oilLevels = listOf("intehai kam", "kam", "theek", "zyada", "sensor ki kharabi"),
        unrecognisedCode = "na-maloom code {code}",
        notPermitted = "Is jawab ke liye zaroori gaari ka data parhne ki ijazat nahi hai.",
    ),
    val urScript: RegisterTexts = RegisterTexts(
        vehicleStatus = "{summary}۔ یہ آپ کی گاڑی کا موجودہ حال ہے۔",
        liveValue = "{label} {value} ہے{age}۔",
        noLiveMetrics = "اس گاڑی سے ابھی کوئی لائیو سگنل نہیں آ رہا۔",
        noSuchMetric = "{label} اس گاڑی میں دستیاب نہیں ہے۔",
        noValueYet = "{label} کا ابھی کوئی قابلِ اعتماد قدر نہیں ہے۔",
        noTrips = "ابھی تک کوئی مکمل سفر ریکارڈ نہیں ہوا۔",
        tripSummary = "آپ کا {tripName} {clauses}۔",
        lastTripNoun = "پچھلا سفر",
        distance = "{value} کلومیٹر",
        ignitionStates = listOf("غیر متعین", "لاک", "بند", "ایکسیسری", "آن", "اسٹارٹ ہو رہا ہے"),
        oilLevels = listOf("انتہائی کم", "کم", "معمول کے مطابق", "زیادہ", "سینسر کی خرابی"),
        unrecognisedCode = "نامعلوم کوڈ {code}",
        duration = "دورانیہ",
        averageSpeed = "اوسط رفتار {value} کلومیٹر فی گھنٹہ",
        maxSpeed = "زیادہ سے زیادہ رفتار {value} کلومیٹر فی گھنٹہ",
        score = "ڈرائیونگ اسکور {value}",
        noTripsInPeriod = "اس عرصے میں کوئی مکمل سفر نہیں ہوا۔",
        periodSummary = "اس عرصے میں آپ نے {clauses} کیا۔",
        tripsIdentical = "دونوں سفر تقریباً ایک جیسے تھے۔",
        onlyOneTrip = "صرف ایک سفر ریکارڈ ہوا ہے، اس لیے موازنہ ممکن نہیں۔",
        tripComparison = "پچھلے سفر کے مقابلے میں {clauses}۔",
        noTrend = "ابھی اس سگنل کا کافی ڈیٹا نہیں ہے۔",
        trendSummary = "{label} کا {window} میں کم از کم {min}{unit}، زیادہ سے زیادہ {max}{unit}، اوسط {avg}{unit} ہے۔",
        noScore = "ابھی تک کوئی اسکور والا سفر نہیں ہے۔",
        scoreWithCoverage = "آپ کا ڈرائیونگ اسکور {score} ہے، {coverage}% اجزا پر بنایا گیا۔",
        noScoreToExplain = "ابھی کسی اسکور کو سمجھانے کا ڈیٹا نہیں ہے۔",
        noComponentsToExplain = "کوئی اسکور والا اجزا ڈیٹا کے ساتھ نہیں ملا۔",
        scoreExplanation = "اسکور {score} تھا؛ اس پر سب سے زیادہ اثر {clauses} کا رہا۔",
        noEfficiency = "اس سفر کا ایندھن یا بجلی کا ڈیٹا ابھی نہیں ہے۔",
        efficiencySummary = "کارآمدی: {clauses}۔",
        noHealthData = "گاڑی کے ڈیٹا کی کوئی رپورٹ ابھی نہیں ہے۔",
        healthSummary = "{clauses}۔ یہ صرف ڈیٹا کی صحت ہے، خرابی کی تشخیص نہیں۔",
        freshSignals = "{count} سگنل تازہ ہیں",
        staleSignals = "{count} پرانے ہیں",
        componentPhrase = "{component} {score} تھا",
        deltaBetter = "{component} بہتر ہوا ({change}{unit})",
        deltaWorse = "{component} خراب ہوا ({change}{unit})",
        deltaSame = "{component} تقریباً ویسا ہی رہا",
        durationMinutes = "{value} منٹ",
        durationHoursMinutes = "{value} گھنٹے {minutes} منٹ",
        durationSeconds = "{value} سیکنڈ",
        coverageNote = "مکمل",
        freshnessNote = "، {age} پہلے",
        listSeparator = "، ",
        clauseSeparator = "، اور ",
        simulatedSuffix = " (یہ مصنوعی ڈیٹا ہے، اصل گاڑی کا نہیں۔)",
        // Same rule as the Roman-Urdu table: the window phrase is authored, not inherited
        // from the English default.
        trendWindow = "30 منٹ",
        notPermitted = "اس جواب کے لیے ضروری گاڑی کا ڈیٹا پڑھنے کی اجازت نہیں ہے۔",
    ),
) {

    /** The register's table. UNKNOWN and MIXED resolve to Urdu script, which is the safer
     *  default for a language the detector could not pin: an Urdu-script reply to a
     *  mixed utterance is understandable, an English one is not. */
    fun forRegister(language: Language): RegisterTexts = when (language) {
        Language.EN -> en
        Language.ROMAN_UR -> romanUr
        Language.UR_SCRIPT, Language.MIXED -> urScript
    }
}

/**
 * One register's analytics prose.
 *
 * Every field is a template. `duration` is a PREFIX used before an already-rendered duration
 * (the renderer owns the unit choice — minutes, hours+minutes, or seconds — so the phrasing
 * stays correct in all three registers without three copies of the same arithmetic).
 */
data class RegisterTexts(
    val vehicleStatus: String = "Right now: {summary}.",
    val liveValue: String = "{label} is {value}{age}.",
    val noLiveMetrics: String = "I don't have any live signals from this car yet.",
    val noSuchMetric: String = "{label} isn't available on this vehicle.",
    val noValueYet: String = "I don't have a reading for {label} yet.",
    val noTrips: String = "I don't have any completed trips yet.",
    val tripSummary: String = "Your {tripName} was {clauses}.",
    val lastTripNoun: String = "last trip",
    val distance: String = "{value} km",
    val duration: String = "duration",
    val averageSpeed: String = "average speed {value} km/h",
    val maxSpeed: String = "top speed {value} km/h",
    val score: String = "driving score {value}",
    val noTripsInPeriod: String = "I don't have any completed trips in that period.",
    val periodSummary: String = "In that period you covered {clauses}.",
    val tripsIdentical: String = "Those two trips were about the same.",
    val onlyOneTrip: String = "I only have one trip recorded, so I can't compare.",
    val tripComparison: String = "Compared with your previous trip, {clauses}.",
    val noTrend: String = "I don't have enough data for that signal yet.",
    val trendSummary: String = "{label} over the last {window}: min {min}{unit}, max {max}{unit}, average {avg}{unit}.",
    val noScore: String = "I don't have a scored trip yet.",
    val scoreWithCoverage: String = "Your driving score is {score}, based on {coverage}% of the inputs.",
    val noScoreToExplain: String = "I don't have enough data to explain a score yet.",
    val noComponentsToExplain: String = "No scoreable component had data for that trip.",
    val scoreExplanation: String = "Your score was {score}; the biggest effect came from {clauses}.",
    val noEfficiency: String = "I don't have fuel-consumption data for that trip.",
    val efficiencySummary: String = "Efficiency: {clauses}.",
    val noHealthData: String = "I don't have a data-health report yet.",
    val healthSummary: String = "{clauses}. That's data health, not a mechanical diagnosis.",
    val freshSignals: String = "{count} signals fresh",
    val staleSignals: String = "{count} stale",
    val componentPhrase: String = "{component} at {score}",
    val deltaBetter: String = "{component} improved by {change}{unit}",
    val deltaWorse: String = "{component} got worse by {change}{unit}",
    val deltaSame: String = "{component} stayed about the same",
    val durationMinutes: String = "{value} min",
    val durationHoursMinutes: String = "{value} h {minutes} min",
    val durationSeconds: String = "{value} s",
    val coverageNote: String = "full",
    val freshnessNote: String = ", as of {age}",
    val listSeparator: String = ", ",
    /**
     * Plan Phase 5: appended to every GROUNDED answer while the bound vehicle is the simulator, so a
     * simulated figure is never spoken or shown as a measurement (the frozen VehicleState has no
     * provenance field; the origin is declared at the binding — `VehicleDataOrigin`).
     */
    val simulatedSuffix: String = " (Simulated data, not from a real vehicle.)",
    val clauseSeparator: String = ", and ",
    val trendWindow: String = "30 minutes",
    /** AOSP VehicleIgnitionState 0..5 (UNDEFINED, LOCK, OFF, ACC, ON, START), in this register. */
    val ignitionStates: List<String> = listOf("undefined", "locked", "off", "accessory", "on", "starting"),
    /** AOSP VehicleOilLevel 0..4 (CRITICALLY_LOW, LOW, NORMAL, HIGH, ERROR), in this register. */
    val oilLevels: List<String> = listOf("critically low", "low", "normal", "high", "a sensor error"),
    val unrecognisedCode: String = "an unrecognised code {code}",
    /** ADR-092: a sensor this answer reads is not permitted — refused, stated, never answered from the rest. */
    val notPermitted: String = "I'm not permitted to read the vehicle data this answer needs.",
) {
    /** Duration rendered in this register's own phrasing. */
    fun durationText(seconds: Long): String = when {
        seconds < 60 -> durationSeconds.replace("{value}", seconds.toString())
        seconds < 3600 -> durationMinutes.replace(
            "{value}",
            (seconds / 60).toString(),
        )
        else -> durationHoursMinutes
            .replace("{value}", (seconds / 3600).toString())
            .replace("{minutes}", ((seconds % 3600) / 60).toString())
    }
}

/**
 * English names for the metrics a driver would ask about.
 *
 * Kept beside the register texts rather than in resources because these are REPLY content,
 * not chrome: the same pattern the shell's `LabelSpec` split already draws (chrome in
 * resources, prose in the responder).
 */
object MetricLabels {
    const val VEHICLE_SPEED = "speed"
    const val ENGINE_RPM = "engine speed"
    const val FUEL_LEVEL = "fuel level"
    const val GEAR_SELECTION = "selected gear"
    const val IGNITION_STATE = "ignition state"
    const val ODOMETER = "odometer"
    const val AMBIENT_TEMP = "outside temperature"
    const val COOLANT_TEMP = "coolant temperature"

    // Guardian F1 (2026-10-11): every vehicle signal the provider can bind gets a name, so no reply
    // ever speaks a raw metric id ("FUEL_LEVEL_LOW off") — pinned by MetricLabelsCoverageTest.
    const val ENGINE_LOAD = "engine load"
    const val THROTTLE_POSITION = "throttle position"
    const val HVAC_TEMPERATURE = "cabin temperature setting"
    const val HVAC_POWER = "climate power"
    const val HVAC_FAN_SPEED = "fan speed"
    const val AUDIO_VOLUME = "audio volume"
    const val FUEL_LEVEL_LOW = "low-fuel warning"
    const val RANGE_REMAINING = "range remaining"
    const val ENGINE_OIL_LEVEL = "engine oil level"
    const val ENGINE_FUEL_RATE = "fuel use rate"

    // EV telemetry rung 3 (ADR-085): the four VHAL-backed EV signals get reply names the day
    // they join MetricIds — the coverage test pins the pair, so neither lands without the other.
    const val EV_BATTERY_LEVEL = "battery level"
    const val EV_CHARGE_PORT_CONNECTED = "charge port"
    const val EV_BATTERY_CAPACITY = "battery capacity"
    const val EV_INSTANTANEOUS_CHARGE_RATE = "charge rate"

    // ACR-D2 (ADR-119): the OBD-II signals added with mode-01 PIDs and ATRV — named the day they join.
    const val SHORT_FUEL_TRIM_B1 = "short-term fuel trim (bank 1)"
    const val LONG_FUEL_TRIM_B1 = "long-term fuel trim (bank 1)"
    const val SHORT_FUEL_TRIM_B2 = "short-term fuel trim (bank 2)"
    const val LONG_FUEL_TRIM_B2 = "long-term fuel trim (bank 2)"
    const val INTAKE_MANIFOLD_PRESSURE = "intake manifold pressure"
    const val TIMING_ADVANCE = "timing advance"
    const val INTAKE_AIR_TEMP = "intake air temperature"
    const val MAF_AIR_FLOW = "mass air flow"
    const val RUN_TIME_SINCE_START = "run time since the engine started"
    const val DISTANCE_WITH_MIL_ON = "distance driven with the check-engine light on"
    const val BAROMETRIC_PRESSURE = "barometric pressure"
    const val CONTROL_MODULE_VOLTAGE = "control module voltage"
    const val ENGINE_OIL_TEMP = "engine oil temperature"
    const val ADAPTER_SUPPLY_VOLTAGE = "battery voltage at the OBD port (measured by the adapter)"

    /** The reply name for a vehicle metric id; null for an id this table does not know. */
    fun forMetric(id: String): String? = when (id) {
        MetricIds.VEHICLE_SPEED -> VEHICLE_SPEED
        MetricIds.ENGINE_RPM -> ENGINE_RPM
        MetricIds.FUEL_LEVEL -> FUEL_LEVEL
        MetricIds.GEAR_SELECTION -> GEAR_SELECTION
        MetricIds.IGNITION_STATE -> IGNITION_STATE
        MetricIds.ODOMETER -> ODOMETER
        MetricIds.AMBIENT_TEMP -> AMBIENT_TEMP
        MetricIds.COOLANT_TEMP -> COOLANT_TEMP
        MetricIds.ENGINE_LOAD -> ENGINE_LOAD
        MetricIds.THROTTLE_POSITION -> THROTTLE_POSITION
        MetricIds.HVAC_TEMPERATURE -> HVAC_TEMPERATURE
        MetricIds.HVAC_POWER -> HVAC_POWER
        MetricIds.HVAC_FAN_SPEED -> HVAC_FAN_SPEED
        MetricIds.AUDIO_VOLUME -> AUDIO_VOLUME
        MetricIds.FUEL_LEVEL_LOW -> FUEL_LEVEL_LOW
        MetricIds.RANGE_REMAINING -> RANGE_REMAINING
        MetricIds.ENGINE_OIL_LEVEL -> ENGINE_OIL_LEVEL
        MetricIds.ENGINE_FUEL_RATE -> ENGINE_FUEL_RATE
        MetricIds.EV_BATTERY_LEVEL -> EV_BATTERY_LEVEL
        MetricIds.EV_CHARGE_PORT_CONNECTED -> EV_CHARGE_PORT_CONNECTED
        MetricIds.EV_BATTERY_CAPACITY -> EV_BATTERY_CAPACITY
        MetricIds.EV_INSTANTANEOUS_CHARGE_RATE -> EV_INSTANTANEOUS_CHARGE_RATE
        MetricIds.SHORT_FUEL_TRIM_B1 -> SHORT_FUEL_TRIM_B1
        MetricIds.LONG_FUEL_TRIM_B1 -> LONG_FUEL_TRIM_B1
        MetricIds.SHORT_FUEL_TRIM_B2 -> SHORT_FUEL_TRIM_B2
        MetricIds.LONG_FUEL_TRIM_B2 -> LONG_FUEL_TRIM_B2
        MetricIds.INTAKE_MANIFOLD_PRESSURE -> INTAKE_MANIFOLD_PRESSURE
        MetricIds.TIMING_ADVANCE -> TIMING_ADVANCE
        MetricIds.INTAKE_AIR_TEMP -> INTAKE_AIR_TEMP
        MetricIds.MAF_AIR_FLOW -> MAF_AIR_FLOW
        MetricIds.RUN_TIME_SINCE_START -> RUN_TIME_SINCE_START
        MetricIds.DISTANCE_WITH_MIL_ON -> DISTANCE_WITH_MIL_ON
        MetricIds.BAROMETRIC_PRESSURE -> BAROMETRIC_PRESSURE
        MetricIds.CONTROL_MODULE_VOLTAGE -> CONTROL_MODULE_VOLTAGE
        MetricIds.ENGINE_OIL_TEMP -> ENGINE_OIL_TEMP
        MetricIds.ADAPTER_SUPPLY_VOLTAGE -> ADAPTER_SUPPLY_VOLTAGE
        else -> null
    }
}

/**
 * Fuel/range/oil rung, audit DC-1: the closed code tables the narrator says code-valued signals
 * with. Gear letters are the same in every register (the shell shows the same letters).
 */
internal object CodeWords {
    val CODE_METRICS: Set<String> = setOf(MetricIds.GEAR_SELECTION, MetricIds.IGNITION_STATE, MetricIds.ENGINE_OIL_LEVEL)

    /**
     * AOSP VehicleGear, the platform jar's values (ADR-097): N 1, R 2, P 4, D 8, then gears 1..9 as
     * 16..4096. (It was shifted one bit, copied from the UI table's same mistake.)
     */
    internal val GEARS: Map<Long, String> = mapOf(1L to "N", 2L to "R", 4L to "P", 8L to "D") +
        (1..9).associate { (8L shl it) to it.toString() }

    /** The word for [raw] in [text]'s register, or null for an unknown or non-integer code. */
    fun wordFor(metricId: String, raw: Double, text: RegisterTexts): String? {
        if (raw.isNaN() || raw % 1.0 != 0.0) return null
        val code = raw.toLong()
        return when (metricId) {
            MetricIds.GEAR_SELECTION -> GEARS[code]
            MetricIds.IGNITION_STATE -> if (code in 0L..5L) text.ignitionStates.getOrNull(code.toInt()) else null
            MetricIds.ENGINE_OIL_LEVEL -> if (code in 0L..4L) text.oilLevels.getOrNull(code.toInt()) else null
            else -> null
        }
    }
}
