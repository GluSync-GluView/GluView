package com.gluview.app.data.sibionics

/**
 * Interface comum para os protocolos de sensor Sibionics:
 *   - [SibionicsV110Protocol]: Sibionics Nacional (protocolo v1.1.0, transmite automático)
 *   - [SibionicsV112Protocol]: Sibionics Chinês  (protocolo v1.1.2, Sugar Joy / família LT25xx;
 *     requer comando de início no FF32, depois transmite pacotes AA 55 09)
 *
 * Ambos produzem [Reading] com os mesmos campos e caem no mesmo pipeline
 * Room → notificação → widgets → alertas.
 *
 * Regra de ouro: NENHUMA implementação deve cortar leituras por `index`/idade.
 */
interface SibionicsProtocol {

    /** Uma leitura calibrada. `index` = minutos desde o início do sensor. */
    data class Reading(
        val index: Int,
        val mgdl: Int,
        val mmol: Double,
        val trend: Int,
        /** Corrente bruta (ISIG) do sensor, quando disponível. Base da calibração v1.1.2. 0 = n/d. */
        val rawCurrent: Int = 0,
        /** Tensão da bateria do sensor em mV, quando disponível (v1.1.2). 0 = n/d. */
        val batteryMv: Int = 0,
        /**
         * `true` quando este `mgdl` difere do da leitura anterior processada pela mesma conexão
         * (a `.so` "confirmou"/mudou de valor); `false` quando repete o valor anterior (ainda na
         * janela de observação interna do algoritmo — ver modos "Todas"/"Precisas a cada 5min" em
         * Ajustes > Sensor). Default `true` para protocolos sem esse conceito (v1.1.0/Libre2).
         */
        val confirmed: Boolean = true,
        /** Quantos minutos o sensor ainda tem para mandar depois deste (v1.1.2 e GS3). null = não informa. */
        val remaining: Int? = null,
        /** Seta já traduzida, para protocolo com tabela própria de tendência (GS3). null = usa [trend]. */
        val arrow: String? = null,
        /** O algoritmo de fábrica avisou que o valor não é confiável (corrente zero, salto). Só para o gráfico. */
        val unreliable: Boolean = false,
        /** Medido abaixo de 20 °C ou acima de 42 °C, onde a compensação da temperatura para: o valor sai deslocado. Vale para mostrar e alarmar, não para dose. */
        val shifted: Boolean = false
    ) {
        /** Reconstrói o timestamp do início do sensor a partir do index. */
        fun sensorStartMs(nowMs: Long = System.currentTimeMillis()): Long =
            nowMs - index.toLong() * 60_000L
    }

    /**
     * Chamado quando as notificações BLE foram habilitadas (CCCD escrito → FF31 ativo).
     * Protocolo v1.1.0: geralmente não precisa enviar nada.
     * Protocolo v1.1.2: envia o comando de início ("abrir broadcast") via [sendCommand] → FF32.
     */
    fun onReady(sendCommand: (ByteArray) -> Unit)

    /**
     * Chamado para cada pacote recebido na characteristic FF31.
     * Pode chamar [sendCommand] para enviar comandos ao sensor.
     * Retorna 0..N leituras de glicemia decodificadas.
     * NUNCA filtra por idade de sensor.
     */
    fun onPacket(raw: ByteArray, sendCommand: (ByteArray) -> Unit): List<Reading>

    /**
     * Chamado de tempos em tempos com a conexão aberta: é aqui que o protocolo percebe que o sensor não respondeu e
     * repete o pedido, ou segue sem a resposta. Pode devolver leituras que estavam esperando por ela.
     */
    fun onTick(sendCommand: (ByteArray) -> Unit): List<Reading> = emptyList()

    /** Por que este sensor não vai dar leitura até a pessoa mudar alguma coisa. */
    enum class Refusal {
        /** O código da caixa não foi aceito pelo algoritmo. */
        CODE,
        /** O sensor recusou a conta (GS3). */
        ACCOUNT,
        /** Versão do sensor que o app ainda não sabe ler (GS3 V2). */
        VERSION
    }

    /** null = nada foi recusado. */
    val refusal: Refusal? get() = null

    /** O sensor parou de responder nesta conexão: vale abrir outra. */
    val needsReconnect: Boolean get() = false

    /** Libera recursos nativos (contextos JNI). */
    fun release()

    /** Serializa o estado acumulado do algoritmo JNI (v1.1.0 e v1.1.2; o GS3 retorna null). */
    fun getContextJson(): String? = null

    /** Último índice alimentado ao algoritmo, para persistência (v1.1.0 e v1.1.2). -1 = n/d. */
    val lastProcessedIndex: Int get() = -1

    /** Início do sensor (epoch ms) quando o protocolo o confirma sozinho (GS3). 0 = descobrir pelo índice. */
    val sensorStartMs: Long get() = 0L
}
