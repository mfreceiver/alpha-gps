package com.sasch.cameragps.sharednew.bluetooth.location

import kotlin.test.Test
import kotlin.test.assertEquals

class LocationPrecisionPolicyTest {
    @Test
    fun optionalRestrictionDistinguishesAuthorizationUnknownAndExcessiveAccuracy() {
        for (accuracy in listOf(-1.0, 0.0, Double.NaN, Double.POSITIVE_INFINITY, 30.1)) {
            assertEquals(null, locationPrecisionRestriction(false, false, accuracy))
        }
        assertEquals(LocationPrecisionRestriction.ApproximateAuthorization, locationPrecisionRestriction(true, false, 5.0))
        for (accuracy in listOf(-1.0, 0.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(LocationPrecisionRestriction.UnknownAccuracy, locationPrecisionRestriction(true, true, accuracy))
        }
        assertEquals(LocationPrecisionRestriction.ExcessiveAccuracyRadius, locationPrecisionRestriction(true, true, 30.1))
        assertEquals(null, locationPrecisionRestriction(true, true, 30.0))
    }
}
