package com.saschl.cameragps.service.location

import android.content.Context

/** [LocationSource]: platform LocationManager only — no Play Services. */
fun createLocationSource(context: Context): PlatformLocationSource =
    PlatformLocationSource(context.applicationContext)
