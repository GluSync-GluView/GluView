package com.gluview.app.data.aaps.clientcontrol

import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.local.entity.EventLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Plano 25, L1.10e — o que do diário vai ao AAPS (e o que nunca vai). */
class AapsSendCoordinatorTest {
    private fun e(type: String, value: Double, subtype: String = "", deleted: Boolean = false) =
        EventLogEntity(type = type, value = value, subtype = subtype, deleted = deleted)

    @Test fun meals_go_as_whole_grams_and_rapid_insulin_as_units() {
        assertEquals(0.0 to 30, AapsSendCoordinator.doseOf(e(DiaryType.MEAL.key, 29.6)))
        assertEquals(4.5 to 0, AapsSendCoordinator.doseOf(e(DiaryType.INSULIN.key, 4.5, "rapid")))
    }

    @Test fun basal_mixed_zero_deleted_and_other_types_never_go() {
        assertNull(AapsSendCoordinator.doseOf(e(DiaryType.INSULIN.key, 12.0, "basal")))
        assertNull(AapsSendCoordinator.doseOf(e(DiaryType.INSULIN.key, 8.0, "mixed")))
        assertNull(AapsSendCoordinator.doseOf(e(DiaryType.MEAL.key, 0.4)))
        assertNull(AapsSendCoordinator.doseOf(e(DiaryType.INSULIN.key, 0.0, "rapid")))
        assertNull(AapsSendCoordinator.doseOf(e(DiaryType.MEAL.key, 30.0, deleted = true)))
        assertNull(AapsSendCoordinator.doseOf(e(DiaryType.FINGERSTICK.key, 120.0)))
        assertNull(AapsSendCoordinator.doseOf(e(DiaryType.EXERCISE.key, 30.0)))
    }
}
