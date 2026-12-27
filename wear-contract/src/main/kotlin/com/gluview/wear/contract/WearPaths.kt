package com.gluview.wear.contract

/**
 * Caminhos do Data Layer entre o GluView do celular e o do relógio (seção 3.2 de
 * Projeto DM1/GluView/05_sprint_wearos.md). Mudar qualquer valor aqui quebra a conversa com
 * relógios que já têm a versão anterior instalada — só acrescentar, nunca renomear.
 */
object WearPaths {
    /** celular → relógio: [WatchFaceSnapshot] da leitura mais recente (DataClient, urgente). */
    const val READING = "/gluview/reading"

    /** celular → relógio: design do construtor de visor (Fase 9, mostrador próprio — opcional). */
    const val DESIGN = "/gluview/design"

    /** celular → relógio: token de acesso ao GluSync para o relógio buscar sozinho (Fase 7). */
    const val TOKEN = "/gluview/token"

    /** relógio → celular: [WearTokenRefusal], o servidor recusou a credencial (DataItem: chega quando o celular voltar). */
    const val TOKEN_REFUSED = "/gluview/token/refused"

    /**
     * celular → relógio: [WearOwner], de quem são os dados (DataItem: chega na volta, mesmo que o relógio
     * estivesse desligado na troca de conta).
     */
    const val ACCOUNT = "/gluview/account"

    /** relógio → celular: resultado da aplicação de um design. */
    const val ACK = "/gluview/ack"

    /** Capability que o app do relógio anuncia; o celular usa para saber se ele está instalado. */
    const val CAPABILITY = "gluview_wear"

    /** Nome do Asset com o bitmap do minigráfico, desenhado NO CELULAR e anexado ao [READING]. */
    const val ASSET_GRAPH = "graph"

    /**
     * celular → relógio: visor personalizado pronto (plano 16, W3) — DataItem com o APK como Asset
     * [ASSET_FACE], o token do validador em [K_FACE_TOKEN] e [K_FACE_SENT_AT] (força o evento mesmo
     * reenviando o mesmo visor).
     */
    const val WATCHFACE = "/gluview/watchface"
    const val ASSET_FACE = "face"
    const val K_FACE_TOKEN = "token"
    const val K_FACE_SENT_AT = "sentAt"

    /** relógio → celular: resultado da instalação do visor ([FaceAck]). */
    const val WATCHFACE_ACK = "/gluview/watchface/ack"

    /** Anunciada pelo relógio só quando ele tem Watch Face Push (Wear OS 6+). */
    const val CAPABILITY_FACE_PUSH = "gluview_watchface_push"

    // ── Plano 17, Fase 4 — diário e lembretes no relógio ──

    /**
     * relógio → celular: registro do diário feito no relógio. DataItem em `DIARY_ENTRY/<uuid>`: o
     * Data Layer guarda e entrega quando o celular aparecer (fila offline). O celular grava, apaga o
     * item e responde em [DIARY_ACK].
     */
    const val DIARY_ENTRY = "/gluview/diary/entry"

    /** celular → relógio: uuid do registro já gravado no diário do celular (mensagem). */
    const val DIARY_ACK = "/gluview/diary/ack"

    /**
     * celular → relógio: registro que o celular não vai gravar (formato inválido, ou de outra conta que não voltou).
     * DataItem em `DIARY_REFUSED/<uuid>` com o próprio registro: espera o relógio aparecer, para a pessoa saber que
     * precisa registrar de outro jeito. Quem apaga é o relógio, quando a pessoa confirma que viu.
     */
    const val DIARY_REFUSED = "/gluview/diary/refused"

    /** celular → relógio: [WearDayInfo] — resumo do dia, próximo lembrete, avisos e cadastros. */
    const val DAY_INFO = "/gluview/day"

    /** celular → relógio: [WearAlert] — alerta com a vibração escolhida para o tipo (plano 21, F7.1; mensagem). */
    const val ALERT = "/gluview/alert"

    /** relógio → celular: id do [WearAlert] que o relógio acabou de mostrar (mensagem). */
    const val ALERT_ACK = "/gluview/alert/ack"

    /** celular → relógio: [WearAlarmConfig], para o relógio avisar por conta própria (DataItem: chega na volta). */
    const val ALARM_CONFIG = "/gluview/alarmconfig"

    /**
     * celular → relógio: "o celular já avisou" (mensagem; corpo = tipo do alerta). Só evita que o relógio
     * repita o aviso; vai mesmo quando os alertas no relógio estão desligados e o sistema espelha a notificação.
     */
    const val PHONE_ALERTED = "/gluview/phonealerted"
}
