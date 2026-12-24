package com.gluview.app.service

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.remote.dto.NovaMedicaoDto
import com.gluview.app.util.AppLogger
import com.microsoft.signalr.HubConnectionBuilder
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.reactivex.rxjava3.core.Single
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Leituras ao vivo de um paciente acompanhado. */
interface PatientLiveFeed {
    /**
     * Fica aqui enquanto a conexão de [patientId] estiver de pé e devolve se ela chegou a conectar.
     * Cancelar fecha a conexão; o que ainda estiver a caminho é descartado, nunca entregue depois.
     */
    suspend fun listen(patientId: String, onConnected: () -> Unit, onReading: suspend (NovaMedicaoDto) -> Unit): Boolean
}

@Singleton
class SignalRPatientLiveFeed @Inject constructor(
    private val preferences: AppPreferences,
    private val appLogger: AppLogger
) : PatientLiveFeed {

    override suspend fun listen(
        patientId: String, onConnected: () -> Unit, onReading: suspend (NovaMedicaoDto) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val baseUrl = preferences.baseUrl.first().trimEnd('/')
        // Build demo: o DemoBackend só responde HTTP; a consulta por minuto basta.
        if (baseUrl.isBlank() || com.gluview.app.demo.DemoMode.active) return@withContext false

        // As leituras passam por esta fila: quem as aplica é a corrotina deste paciente, então uma
        // resposta atrasada da conexão de outro paciente não tem como chegar à tela.
        val events = Channel<NovaMedicaoDto>(Channel.BUFFERED)
        val connection = HubConnectionBuilder
            .create("$baseUrl/ws/live")
            .withServerTimeout(300_000)
            .withKeepAliveInterval(15_000)
            .withAccessTokenProvider(Single.fromCallable { runBlocking { preferences.accessToken.first() } })
            .build()
        connection.on("NovaMedicao", { dto: NovaMedicaoDto -> events.trySend(dto) }, NovaMedicaoDto::class.java)

        val state = object { @Volatile var connected = false; @Volatile var left = false }
        connection.onClosed { e ->
            appLogger.error("SIGNALR", "Conexão (seguidor) encerrada", mapOf("erro" to (e?.message ?: "desconhecido")))
            events.close()
        }
        val starting = connection.start().subscribe(
            {
                // Saiu enquanto ainda conectava: fecha agora, senão a conexão ficaria aberta sem dono.
                if (state.left) connection.stop()
                else {
                    state.connected = true
                    onConnected()
                    runCatching { connection.send("SubscribePatient", patientId) }
                    appLogger.usage("SIGNALR", "Seguidor conectado ao paciente ativo", mapOf("patientId" to patientId))
                }
            },
            { err ->
                appLogger.error("SIGNALR", "Falha ao conectar (seguidor)", mapOf("erro" to (err?.message ?: "desconhecido")))
                events.close()
            }
        )
        try {
            for (dto in events) onReading(dto)
        } finally {
            state.left = true
            if (state.connected) { connection.stop(); starting.dispose() }
        }
        state.connected
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PatientLiveFeedModule {
    @Binds abstract fun bind(feed: SignalRPatientLiveFeed): PatientLiveFeed
}
