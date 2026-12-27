package com.saschl.cameragps.service.location

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreciseAuthorizationTest {
    @Test
    fun readsActualFineLocationPermissionOnEveryCheck() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val source = PlatformLocationSource(app)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertFalse(source.hasPreciseAuthorization())
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertTrue(source.hasPreciseAuthorization())
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertFalse(source.hasPreciseAuthorization())
    }
}
