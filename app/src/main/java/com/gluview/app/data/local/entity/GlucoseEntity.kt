package com.gluview.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.gluview.app.domain.model.ReadingQuality

@Entity(tableName = "glucose_readings")
data class GlucoseEntity(
    @PrimaryKey val dateMs: Long,
    val sgvMgDl: Double,
    val direction: String,
    val arrow: String,
    val status: String,
    val delta: Int,
    val isStale: Boolean,
    val minutesAgo: Int,
    val fetchedAt: Long = System.currentTimeMillis(),
    // F3/T23 — dados do sensor BLE (nulo para leituras GluSync)
    val rawValue: Double? = null,     // mmol/L bruto do algoritmo antes do fator do usuário
    val calibFactor: Double? = null,  // fator de calibração aplicado (1.0 = sem ajuste)
    val sensorMac: String? = null,    // MAC do sensor BLE que gerou a leitura
    val sensorAgeMin: Int? = null,    // minutos de vida do sensor no momento da leitura (index)
    // Modos de leitura Sibionics (Ajustes > Sensor): true = a .so mudou de valor nesta leitura
    // ("confirmada"); false = repetiu o valor anterior ("provisória"); null = fonte sem o conceito
    // (GluSync/Libre2/v1.1.0). Sempre gravado quando disponível, independente do modo escolhido.
    val confirmed: Boolean? = null,
    // Conta logada no momento da gravação (AppPreferences.userEmail) — isola o cache local por
    // conta quando mais de uma é usada no mesmo aparelho (ex.: conta admin de teste). Linhas
    // anteriores a essa coluna nascem "" e são reclamadas pela 1ª conta que logar depois
    // (GlucoseDao.claimUnownedRows), preservando o histórico já existente.
    val ownerEmail: String = "",
    // Plano 21, F3.1: valor do sensor ANTES da calibração com glicemia capilar (null = sem
    // calibração do usuário). sgvMgDl guarda o calibrado, que é o que o app usa.
    val uncalibratedMgDl: Double? = null,
    // "LO" (-1) ou "HI" (1): o sensor não mediu um número e sgvMgDl é só o valor de apoio (ver
    // SensorRangeMark). Null = leitura comum.
    val rangeMark: Int? = null,
    // O que se pode fazer com esta leitura (ver ReadingQuality): nem toda leitura gravada pode ser a atual ou valer
    // para dose.
    val quality: Int = 0,
    // Período do sensor que a mediu (o startedAt dele em sensor_history). O endereço não basta: no GS2 o transmissor
    // passa de um sensor para o outro. Null = de antes desta coluna, ou de fonte que não registra o início.
    val sensorSession: Long? = null
)

/** O algoritmo do sensor avisou que este valor não é confiável: só para o gráfico, não sai do celular nem entra em conta. */
val GlucoseEntity.unreliable: Boolean get() = ReadingQuality.of(quality) == ReadingQuality.ALGORITHM_WARNING
