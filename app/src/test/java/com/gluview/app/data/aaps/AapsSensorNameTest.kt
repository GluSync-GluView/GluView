package com.gluview.app.data.aaps

import com.gluview.app.data.source.DataSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AapsSensorNameTest {

    /**
     * Nomes (texto + apelidos) do `SourceSensor` do AndroidAPS 4.0.0 (commit `f77abd9`,
     * `core/data/src/commonMain/kotlin/app/aaps/core/data/model/SourceSensor.kt`). O AAPS compara
     * ignorando maiúsculas, mas exige o nome inteiro.
     */
    private val aapsNames = setOf(
        "Dexcom", "AAPS-Dexcom", "Share Follow",
        "Dexcom G6", "AAPS-DexcomG6", "G6 Native",
        "Dexcom G7", "AAPS-DexcomG7", "G7 Native", "G7",
        "Libre1", "Other App", "Network libre", "BlueReader", "Transmiter PL", "Blucon", "Tomato", "Rfduino",
        "LimiTTer", "Bubble", "Atom", "Glimp",
        "Libre2", "Libre2 Native", "Libre3",
        "Medtrum A6", "Medtrum", "Medtrum Native",
        "MM600Series", "Simplera", "Medtronic", "CareLink Follow",
        "SI App", "GS1Sb", "GS3", "AccuChek", "CareSenseAir", "GlucoRx Aidex", "AidexX", "Poctech", "Glunovo",
        "Intelligo", "Sinocare", "iCan", "Sino App", "Anytime", "Glutec", "MQ", "GluPro", "Eversense",
        "Syai Tag", "Ottai", "Instara", "Random", "Unknown"
    ).map { it.lowercase() }.toSet()

    /** Os que o AAPS trata como "filtragem avançada" (`ADVANCED_FILTERING_SENSORS`). */
    private val advancedFiltering = setOf("dexcom", "share follow", "g6 native", "g7 native", "g7", "libre2", "libre2 native", "libre3")

    @Test fun every_source_maps_to_a_name_the_aaps_knows() {
        DataSourceType.entries.forEach { s ->
            val name = AapsSensorName.of(s)
            assertTrue("$s -> '$name' não existe no AAPS", name.lowercase() in aapsNames)
        }
    }

    @Test fun cloud_and_unconfirmed_never_count_as_trusted() {
        assertEquals("Unknown", AapsSensorName.of(DataSourceType.GLUSYNC))
        assertEquals("Unknown", AapsSensorName.of(DataSourceType.MEDLEVENSOHN_SMART2))
        listOf(DataSourceType.GLUSYNC, DataSourceType.MEDLEVENSOHN_SMART2, DataSourceType.LIBRE_BRIDGE_MIAOMIAO,
            DataSourceType.LIBRE_BRIDGE_BUBBLE, DataSourceType.LIBRE_BRIDGE_ATOM, DataSourceType.SIBIONICS_NACIONAL,
            DataSourceType.SIBIONICS_CHINES, DataSourceType.SIBIONICS_GS3, DataSourceType.ACCU_CHEK_SMARTGUIDE,
            DataSourceType.NOTIFICATION_APP, DataSourceType.XDRIP_BROADCAST_IN
        ).forEach { assertTrue("$it não pode ser confiável", AapsSensorName.of(it).lowercase() !in advancedFiltering) }
    }

    @Test fun real_sensors_keep_their_names() {
        assertEquals("Libre2 Native", AapsSensorName.of(DataSourceType.LIBRE2_PLUS))
        assertEquals("Libre3", AapsSensorName.of(DataSourceType.LIBRE3))
        assertEquals("G6 Native", AapsSensorName.of(DataSourceType.DEXCOM_G6))
        assertEquals("GS1Sb", AapsSensorName.of(DataSourceType.SIBIONICS_NACIONAL))
        assertEquals("AccuChek", AapsSensorName.of(DataSourceType.ACCU_CHEK_SMARTGUIDE))
    }
}
