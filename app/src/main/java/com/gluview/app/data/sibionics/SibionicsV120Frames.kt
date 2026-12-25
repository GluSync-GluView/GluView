package com.gluview.app.data.sibionics

/**
 * Chave de 16 letras com que o app se apresenta ao transmissor: cada mercado tem a sua. A do Eco
 * internacional vem do SibionicsKit (um usuário, dez/2026); falta confirmar com um Eco vendido no Brasil.
 */
enum class V120AppKey(internal val ascii: String) {
    INTERNATIONAL("THE544U0TYITE461"),
    CHINA("GKSHGDU0TYA456G4"),
    RUSSIA("LQSS54U0RURUA99J")
}

/**
 * Comando pronto para a característica FF32. [name] identifica o comando no log. [changesSensor] = inicia, acerta
 * ou encerra o sensor; só o [EcoStartFlow] envia, com a autorização da pessoa.
 */
class V120Command(val name: String, val plain: ByteArray, val changesSensor: Boolean = false) {
    val wire: ByteArray get() = SibionicsV120Frames.crypt(plain)
}

/** Um minuto do sensor, como veio no pacote. [dump] e [extra] não têm significado conhecido: só guardar. */
data class EcoRecord(
    /** Minutos desde o início do sensor; o primeiro é 1. */
    val index: Int,
    /** Hora Unix, em segundos, pelo relógio do transmissor. */
    val timeSecs: Long,
    /** Décimos de grau Celsius. */
    val temperatureRaw: Int,
    val dump: Int,
    /** Décimos da unidade do sensor. NÃO é glicemia: quem converte é o [EcoGlucoseEngine]. */
    val currentRaw: Int,
    val extra: Int,
    /** Quantos registros ainda faltam depois deste; 0 = é o mais novo. */
    val remaining: Int
)

internal sealed interface V120Reply {
    /** O transmissor pede que o app se apresente. */
    data object Hello : V120Reply
    /** O transmissor avisa que precisa ser encerrado antes de continuar. Nunca encerrar sem a pessoa confirmar. */
    data object WantsReset : V120Reply
    data class Ack(val command: Int, val status: Int, val aux: Int) : V120Reply
    /** Lista vazia = nada a partir do índice pedido. */
    data class Data(val records: List<EcoRecord>) : V120Reply
    /** Quadro íntegro que o GluView ainda não interpreta. */
    data class Other(val command: Int, val size: Int) : V120Reply
}

/**
 * Quadros do protocolo V120 (GS1 Eco / GS1-P2): `posição da soma · comando · dados · soma`, com RC4 reiniciado
 * a cada pacote e a soma de todos os bytes igual a zero.
 *
 * Fontes: Juggluco 12.0.5 `sibionics/interpret_data.cpp`, gs1-p2-bridge (capturas do app oficial) e SibionicsKit.
 */
internal object SibionicsV120Frames {
    const val CMD_AUTH = 0x01
    const val CMD_TIME = 0x03
    const val CMD_ACTIVATE = 0x07
    const val CMD_DATA = 0x08
    const val CMD_END = 0x10
    const val CMD_INFO = 0xF0

    private const val INFO_WANTS_RESET = 4
    private const val RECORD_SIZE = 8
    /** Tamanho de um pacote de dados sem nenhum registro. */
    private const val DATA_OVERHEAD = 12

    fun crypt(bytes: ByteArray): ByteArray = SibionicsGS3Protocol.rc4Crypt(SibionicsGS3Protocol.RC4_KEY, bytes)

    // ── Montagem ───────────────────────────────────────────────────────────────

    fun auth(mac: String, key: V120AppKey): V120Command = command("autenticar",
        byteArrayOf(CMD_AUTH.toByte(), 0) + SibionicsGS3Protocol.parseMacToAddress(mac).reversedArray() +
            key.ascii.toByteArray(Charsets.US_ASCII))

    /** Continuar a sessão que já está no transmissor. */
    fun continueSession(): V120Command = command("continuar", byteArrayOf(CMD_INFO.toByte(), 7))

    /** Pede os registros a partir de [firstIndex]. */
    fun requestData(firstIndex: Int): V120Command =
        command("pedir registros", byteArrayOf(CMD_DATA.toByte()) + le(firstIndex.toLong(), 2) + ByteArray(2))

    /** O app oficial só envia este antes de um sensor novo. */
    fun newSession(): V120Command = command("nova", byteArrayOf(CMD_INFO.toByte(), 2), changesSensor = true)

    fun activate(unixSecs: Long): V120Command =
        command("iniciar sensor", byteArrayOf(CMD_ACTIVATE.toByte()) + le(unixSecs, 4) + le(1234, 4), changesSensor = true)

    fun setTime(unixSecs: Long): V120Command =
        command("acertar hora", byteArrayOf(CMD_TIME.toByte()) + le(unixSecs, 4), changesSensor = true)

    /** ENCERRA o sensor em uso, sem volta. */
    fun endSession(): V120Command = command("encerrar sensor", byteArrayOf(CMD_END.toByte(), 0), changesSensor = true)

    private fun command(name: String, body: ByteArray, changesSensor: Boolean = false): V120Command {
        val frame = byteArrayOf((body.size + 1).toByte()) + body + 0
        SibionicsGS3Protocol.computeChecksum(frame)
        return V120Command(name, frame, changesSensor)
    }

    private fun le(value: Long, size: Int) = ByteArray(size) { (value shr (8 * it)).toByte() }

    // ── Leitura ────────────────────────────────────────────────────────────────

    /** Null = tamanho ou soma errados: descartar. A saudação também pode vir sem cifra. */
    fun decode(raw: ByteArray): V120Reply? {
        if (raw.contentEquals(PLAIN_HELLO)) return V120Reply.Hello
        val frame = crypt(raw)
        if (!SibionicsGS3Protocol.isValidFrame(frame)) return null
        val command = u8(frame, 1)
        return when {
            command == CMD_INFO && u8(frame, 2) == INFO_WANTS_RESET -> V120Reply.WantsReset
            command == CMD_INFO || frame.size < 5 -> V120Reply.Other(command, frame.size)
            frame.size == 5 && command == 0 -> V120Reply.Hello
            frame.size == 5 -> V120Reply.Ack(command, u8(frame, 2), u8(frame, 3))
            command == CMD_DATA -> data(frame)
            else -> V120Reply.Other(command, frame.size)
        }
    }

    private fun data(frame: ByteArray): V120Reply? {
        val count = u8(frame, 2)
        if (count == 0) return V120Reply.Data(emptyList())
        if (frame.size != DATA_OVERHEAD + RECORD_SIZE * count) return null
        val firstIndex = u16(frame, 3)
        val firstTime = u16(frame, 5) + (u16(frame, 7).toLong() shl 16)
        val afterLast = u16(frame, frame.size - 3)
        return V120Reply.Data(List(count) { i ->
            val at = 9 + RECORD_SIZE * i
            EcoRecord(
                index          = firstIndex + i,
                timeSecs       = firstTime + 60L * i,
                temperatureRaw = u16(frame, at),
                dump           = u16(frame, at + 2),
                currentRaw     = u16(frame, at + 4),
                extra          = u16(frame, at + 6),
                remaining      = afterLast + count - 1 - i
            )
        })
    }

    private fun u8(b: ByteArray, at: Int) = b[at].toInt() and 0xFF
    private fun u16(b: ByteArray, at: Int) = u8(b, at) or (u8(b, at + 1) shl 8)

    private val PLAIN_HELLO = byteArrayOf(4, 0, 0, 0, 0xFC.toByte())
}
