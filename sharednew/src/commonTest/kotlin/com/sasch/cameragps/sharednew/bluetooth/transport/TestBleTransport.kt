package com.sasch.cameragps.sharednew.bluetooth.transport

/** Records the operation identity before a fake generates any replies. */
internal abstract class TestBleTransport : BlePeripheralTransport {
    data class Started(val operation: BleOperation, val token: BleOperationToken) {
        fun answer(event: BleTransportEvent.AttResponse) = BleTransportEvent.OperationCompleted(event, token)
    }

    private val lastStarted = mutableMapOf<String, Started>()

    fun started(identifier: String): Started = lastStarted.getValue(identifier)
    fun correlate(event: BleTransportEvent): BleTransportEvent =
        if (event is BleTransportEvent.AttResponse) {
            lastStarted[event.identifier]?.takeIf { event.answers(it.operation) }?.answer(event) ?: event
        } else event

    override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) = Unit

    final override suspend fun initiateOperation(
        identifier: String,
        operation: BleOperation,
        token: BleOperationToken,
        canRetry: () -> Boolean,
    ): Boolean {
        lastStarted[identifier] = Started(operation, token)
        return when (operation) {
            is BleOperation.Write -> initiateWrite(identifier, operation.characteristicUuid, operation.value)
            is BleOperation.Read -> initiateRead(identifier, operation.characteristicUuid)
            is BleOperation.Subscribe -> initiateSubscribe(identifier, operation.characteristicUuid, operation.enable)
            BleOperation.DiscoverServices -> initiateDiscoverServices(identifier)
            is BleOperation.RequestMtu -> false
        }
    }

    protected open fun initiateWrite(identifier: String, characteristicUuid: String, value: ByteArray): Boolean = false
    protected open fun initiateRead(identifier: String, characteristicUuid: String): Boolean = false
    protected open fun initiateSubscribe(identifier: String, characteristicUuid: String, enable: Boolean): Boolean = false
    protected open fun initiateDiscoverServices(identifier: String): Boolean = false
}
