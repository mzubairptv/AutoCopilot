package com.aurocopilot.aaos

import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.domain.analytics.VehicleDataOrigin

/**
 * ADR-135 D4.3 (2026-11-06 review): whether this build, on this device, has NO usable speech recognizer —
 * an INFO_ONLY build on the platform's on-device recognizer, below Android 13 (handing the recognizer our
 * captured audio needs API 33; below it [AndroidSpeechRecognitionEngine] always reports unavailable).
 *
 * When true, a mic press asks for NO permission and opens NO AudioRecord: it states
 * `shell_mic_voice_unavailable` instead. Before this, an Android 10 unit asked for RECORD_AUDIO, recorded
 * an utterance, and only then said recognition was unavailable — a permission prompt and a recording
 * for nothing.
 *
 * Scoped to the two head-unit builds. INFO_ONLY first (ADR-135); OBD_ADAPTER since ACR-H5 (ADR-137) took it to Android
 * 10, which also means no prompt and no recording on Android 12 there, where the driver used to be asked and then told
 * voice was unavailable. PLATFORM (minSdk 35) can never be below Android 13. A non-platform ASR binding (FAKE fixture, LOCAL_SERVER debug) is unaffected.
 * Pure, so the JVM tests pin the table.
 */
internal fun voiceInputUnavailable(origin: VehicleDataOrigin, asrBinding: AsrBinding, sdkInt: Int): Boolean =
    (origin == VehicleDataOrigin.INFO_ONLY || origin == VehicleDataOrigin.OBD_ADAPTER) && asrBinding == AsrBinding.PLATFORM_ON_DEVICE && sdkInt < ANDROID_13_API

/** Android 13 (TIRAMISU) — the first level whose recognizer accepts the app's own captured audio. */
internal const val ANDROID_13_API = 33

/**
 * P1 (ADR-048): the microphone's ANDROID RUNTIME permission state, as a CLOSED set.
 *
 * This is a different question from [com.aurocopilot.domain.PermissionState], which is the
 * frozen CAR-capability gate the deterministic chain consumes (CarService re-enforces every
 * property call regardless). RECORD_AUDIO is not a car capability and no platform layer
 * re-enforces it: until this rung the manifest declared it, the instrumented harness granted it
 * with `GrantPermissionRule`, and **production code never asked for it at all** — so on a real
 * device `AudioRecord` initialized in an error state and every mic press stated a capture
 * refusal the driver had no way to fix.
 *
 * [PERMANENTLY_DENIED] is the state that makes this enum worth having rather than a boolean.
 * Android reports `shouldShowRequestPermissionRationale == false` BOTH before the first request
 * and after a "don't ask again" denial, and in the second case a `RequestPermission` launch
 * shows **no dialog at all** — it returns denied immediately, forever. Collapsing that into
 * "not granted" is how an app ends up with a button that looks like it should work and cannot,
 * which is the fail-open shape this platform bans elsewhere.
 */
internal enum class MicPermissionState {
    /** Never asked. The first press is what asks; nothing is wrong yet, so nothing is stated. */
    NOT_YET_ASKED,

    /** Granted. The mic works; per-press outcomes are [pushToTalkStatusLabel]'s job. */
    GRANTED,

    /** Denied, but re-requestable — the platform will show the dialog again. */
    DENIABLE,

    /**
     * Denied and NOT re-requestable: a request would show no dialog. The only route that can
     * change this is the system settings screen for this package.
     */
    PERMANENTLY_DENIED,
}

/**
 * The closed-set mapping, as a pure function — no Android types, so the four states (and the
 * two `showRationale == false` cases that must NOT collapse) are unit-testable on the JVM.
 *
 * @param granted `checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED`
 * @param showRationale `shouldShowRequestPermissionRationale(RECORD_AUDIO)`
 * @param hasRequested whether THIS app has already launched a request in this install — the
 *   only thing that distinguishes "never asked" from "asked and blocked", because the platform
 *   answers `false` to both.
 */
internal fun micPermissionState(
    granted: Boolean,
    showRationale: Boolean,
    hasRequested: Boolean,
): MicPermissionState = when {
    granted -> MicPermissionState.GRANTED
    !hasRequested -> MicPermissionState.NOT_YET_ASKED
    showRationale -> MicPermissionState.DENIABLE
    else -> MicPermissionState.PERMANENTLY_DENIED
}

/**
 * Whether a mic press should LAUNCH a permission request.
 *
 * False for [MicPermissionState.PERMANENTLY_DENIED] on purpose: launching there is a no-op that
 * reads as a broken button. False for [MicPermissionState.GRANTED] because there is nothing to
 * ask for — the press is a capture.
 */
internal fun micShouldRequest(state: MicPermissionState): Boolean = when (state) {
    MicPermissionState.NOT_YET_ASKED, MicPermissionState.DENIABLE -> true
    MicPermissionState.GRANTED, MicPermissionState.PERMANENTLY_DENIED -> false
}

/**
 * The driver-facing permission line, or null when there is nothing to state.
 *
 * Null for [MicPermissionState.NOT_YET_ASKED] deliberately: before the first press nothing has
 * gone wrong, and a permission warning on a screen the driver has not touched yet would be
 * noise. The press is what surfaces the question.
 *
 * P2 (ADR-049): returns a resource-backed [LabelSpec], not prose. This is the refactor P1's
 * record named as owed — the label is resolved in Compose against the chrome language, so the
 * permission line is bilingual like everything else on the surface.
 */
internal fun micStatusLabel(state: MicPermissionState): LabelSpec? = when (state) {
    MicPermissionState.GRANTED, MicPermissionState.NOT_YET_ASKED -> null
    MicPermissionState.DENIABLE -> LabelSpec(R.string.shell_mic_permission_denied)
    MicPermissionState.PERMANENTLY_DENIED -> LabelSpec(R.string.shell_mic_permission_blocked)
}

/**
 * The label of the affordance that can actually change the state, or null when none can.
 *
 * The two non-null answers are DIFFERENT ACTIONS, not two wordings of one: a re-request shows
 * the platform dialog, and a settings intent is the only thing that can move a permanently
 * denied permission. A single "Fix microphone" button would have to guess which.
 */
internal fun micActionLabel(state: MicPermissionState): LabelSpec? = when (state) {
    MicPermissionState.GRANTED, MicPermissionState.NOT_YET_ASKED -> null
    MicPermissionState.DENIABLE -> LabelSpec(R.string.shell_mic_action_allow)
    MicPermissionState.PERMANENTLY_DENIED -> LabelSpec(R.string.shell_mic_action_settings)
}

/**
 * What a microphone press DISPATCHES — the gate's decision as a value rather than as a side
 * effect.
 *
 * This exists so "the capture is not called when the permission is missing" is an assertion a
 * test can make directly, instead of being inferred from the absence of a capture's aftermath.
 * [MicPressAction.CAPTURE] is the only member that reaches `beginPushToTalk`; every non-granted
 * state resolves to one of the other two, and that is a property of this pure function, so it
 * is exhaustively checkable on the JVM rather than only observable on a device.
 */
internal enum class MicPressAction {
    /** Dispatch the capture — granted, and only then. */
    CAPTURE,

    /** Launch the platform permission request. */
    REQUEST,

    /** Open this package's system settings page — the only route out of a permanent denial. */
    OPEN_SETTINGS,
}

/**
 * The gate. Deliberately expressed through [micShouldRequest] rather than re-deriving the
 * condition: two sources of truth for "can a request do anything here" is exactly how a screen
 * ends up offering an affordance the press will not take.
 */
internal fun micPressAction(state: MicPermissionState): MicPressAction = when {
    state == MicPermissionState.GRANTED -> MicPressAction.CAPTURE
    micShouldRequest(state) -> MicPressAction.REQUEST
    else -> MicPressAction.OPEN_SETTINGS
}
