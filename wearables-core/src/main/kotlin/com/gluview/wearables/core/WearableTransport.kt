package com.gluview.wearables.core

import kotlinx.coroutines.flow.Flow

/** O que aconteceu com um envio. */
enum class SendResult {
    DELIVERED,
    /** O aparelho busca sozinho (Garmin, Zepp OS): espera a próxima consulta dele. */
    WAITING,
    /** Saiu, mas não há como saber se alguém do outro lado recebeu. */
    UNCONFIRMED,
    /** Tocou, e a pessoa não respondeu (a "chamada" das Huami). */
    NO_ANSWER,
    FAILED
}

/** Transporte/aparelho concreto. Implementações reais falam BLE/protocolo; testes usam transporte falso. */
interface WearableTransport {
    val info: WearableDeviceInfo
    val events: Flow<WearableEvent>

    suspend fun connect(): Boolean
    suspend fun disconnect()
    suspend fun isConnected(): Boolean

    /** Envia um comando; retorna true se aceito/enviado. */
    suspend fun send(command: WearableCommand): Boolean

    /** Como [send], dizendo o que houve. Quem só sabe "foi" ou "não foi" não precisa implementar. */
    suspend fun deliver(command: WearableCommand): SendResult = if (send(command)) SendResult.DELIVERED else SendResult.FAILED
}
