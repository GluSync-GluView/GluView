package com.gluview.app.data.diary

import com.gluview.app.data.local.entity.EventLogEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plano 25, L1.7 — o AndroidAPS só aceita EXCLUIR um carbo/insulina que já conhece; mudar valor,
 * hora ou tipo de uma dose tem de virar "apaga + cria novo".
 */
class DiaryAapsIdentifierTest {
    private val meal = EventLogEntity(occurredAt = 1_000L, type = DiaryType.MEAL.key, value = 30.0, uuid = "m")
    private val rapid = EventLogEntity(occurredAt = 1_000L, type = DiaryType.INSULIN.key, subtype = "rapid", value = 4.0, uuid = "r")
    private val basal = EventLogEntity(occurredAt = 1_000L, type = DiaryType.INSULIN.key, subtype = "basal", value = 12.0, uuid = "b")
    private val note = EventLogEntity(occurredAt = 1_000L, type = DiaryType.NOTE.key, notes = "a", uuid = "n")

    @Test fun dose_changes_need_a_new_identifier() {
        assertTrue(DiaryTreatmentMapper.needsNewIdentifier(meal, meal.copy(value = 60.0)))
        assertTrue(DiaryTreatmentMapper.needsNewIdentifier(meal, meal.copy(occurredAt = 2_000L)))
        assertTrue(DiaryTreatmentMapper.needsNewIdentifier(rapid, rapid.copy(value = 5.0)))
        assertTrue(DiaryTreatmentMapper.needsNewIdentifier(rapid, rapid.copy(subtype = "basal")))   // sai do IOB do AAPS
        assertTrue(DiaryTreatmentMapper.needsNewIdentifier(basal, basal.copy(subtype = "rapid")))   // entra no IOB do AAPS
    }

    @Test fun other_changes_keep_the_identifier() {
        assertFalse(DiaryTreatmentMapper.needsNewIdentifier(meal, meal.copy(notes = "almoço", kcal = 400.0)))
        assertFalse(DiaryTreatmentMapper.needsNewIdentifier(rapid, rapid.copy(itemName = "Fiasp")))
        assertFalse(DiaryTreatmentMapper.needsNewIdentifier(basal, basal.copy(value = 14.0)))      // basal vai como nota
        assertFalse(DiaryTreatmentMapper.needsNewIdentifier(note, note.copy(notes = "b", occurredAt = 5_000L)))
    }
}
