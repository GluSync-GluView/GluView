package com.gluview.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Plano 27, E1 — registro do diário já enviado ao Nightscout próprio: [uuid] do registro local,
 * [nsId] = `_id` que o servidor devolveu (null se ele não devolveu; aí a exclusão procura pelo
 * `identifier`), [sentUpdatedAt] = versão enviada. Vale para um servidor só: trocar o endereço
 * limpa a tabela.
 */
@Entity(tableName = "own_ns_treatment")
data class OwnNsTreatmentEntity(
    @PrimaryKey val uuid: String,
    val nsId: String?,
    val sentUpdatedAt: Long,
    val occurredAt: Long
)
