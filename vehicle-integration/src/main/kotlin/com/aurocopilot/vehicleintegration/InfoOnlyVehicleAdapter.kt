package com.aurocopilot.vehicleintegration

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * ACR-H3 (ADR-135): the vehicle binding of an INFO_ONLY build — an aftermarket Android infotainment
 * unit that has no `android.car`, no CarService, no VHAL, no CAN bus and no OBD-II adapter.
 *
 * It is the honest answer to "there is no vehicle here", not a simulation:
 *
 * - **Discovers nothing.** [getCapabilities] is empty, so the capability registry is empty and the
 *   policy engine denies every tool call with CAPABILITY_ERROR before an adapter is ever asked.
 * - **Reads nothing.** [getProperty] throws CAPABILITY_ERROR for every id; [getVehicleState] is empty;
 *   value streams are empty. No value — real or synthetic — is ever produced.
 * - **Controls nothing.** [setProperty] / [executeCommand] answer REPORTED_FAILURE with a
 *   CAPABILITY_ERROR reference (defence in depth: the policy engine has already denied).
 * - **Knows no driving state.** [drivingState] and [drivingStateUpdates] keep the port's default
 *   [com.aurocopilot.domain.UxMode.UNKNOWN], which every consumer treats as DRIVING (restrictive).
 *   There is no source to observe, and absence is never read as a parked car (ADR-062 / ADR-063).
 *
 * Pure JVM: no `android.*` and no `android.car` import, so it is host-testable and cannot touch a
 * platform service by construction.
 */
class InfoOnlyVehicleAdapter(
    private val clock: () -> Instant = { Instant.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
) : VehicleAdapter {

    private val errors = MutableSharedFlow<VehicleError>(extraBufferCapacity = 1)

    override fun getCapabilities(): List<VehicleCapability> = emptyList()

    override fun getProperty(id: String): Value =
        throw VehicleAdapterException(newError("getProperty: this device has no vehicle connection ('$id')"))

    override fun setProperty(id: String, value: Value): VehicleCommandResult =
        refused(idGenerator(), idGenerator(), "setProperty: this device has no vehicle connection ('$id')")

    override fun subscribeToProperty(id: String): Flow<Value> = emptyFlow()

    override val subscriptionErrors: SharedFlow<VehicleError> = errors.asSharedFlow()

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
        refused(cmd.commandId, cmd.correlationId, "executeCommand: this device has no vehicle connection ('${cmd.capability}')")

    override fun getVehicleState(): VehicleStateSnapshot = emptyMap()

    private fun refused(commandId: UUID, correlationId: UUID, detail: String): VehicleCommandResult {
        val error = newError(detail, correlationId)
        return VehicleCommandResult(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = commandId,
            correlationId = correlationId,
            outcome = CommandOutcome.REPORTED_FAILURE,
            reportedValue = null,
            errorRef = error.errorId,
            timestamp = clock(),
        )
    }

    private fun newError(detail: String, correlationId: UUID? = null) = VehicleError(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        errorId = idGenerator(),
        type = ErrorType.CAPABILITY_ERROR,
        // Logged only, never shown to the user (Part 21 propagation rule).
        internalDetail = detail,
        userTemplateKey = "error.${ErrorType.CAPABILITY_ERROR.name.lowercase()}",
        correlationId = correlationId,
        layer = ErrorLayer.L8,
        timestamp = clock(),
    )
}
