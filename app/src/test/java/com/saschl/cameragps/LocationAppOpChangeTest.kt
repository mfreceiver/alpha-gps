package com.saschl.cameragps

import android.app.AppOpsManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationAppOpChangeTest {
    @Test
    fun onlyOwnLocationChangesAreRelevant() {
        val own = "cn.vectory.alphagps"
        assertTrue(isLocationAppOpChange(AppOpsManager.OPSTR_FINE_LOCATION, own, own))
        assertTrue(isLocationAppOpChange(AppOpsManager.OPSTR_COARSE_LOCATION, own, own))
        assertFalse(isLocationAppOpChange(AppOpsManager.OPSTR_FINE_LOCATION, "other", own))
        assertFalse(isLocationAppOpChange(AppOpsManager.OPSTR_CAMERA, own, own))
        assertFalse(isLocationAppOpChange(null, own, own))
        assertFalse(isLocationAppOpChange(AppOpsManager.OPSTR_FINE_LOCATION, null, own))
    }
}
