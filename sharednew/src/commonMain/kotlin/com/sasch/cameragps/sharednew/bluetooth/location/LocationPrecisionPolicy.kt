package com.sasch.cameragps.sharednew.bluetooth.location

/** Why a fresh fix cannot be sent under the optional precision restriction. */
enum class LocationPrecisionRestriction { ApproximateAuthorization, UnknownAccuracy, ExcessiveAccuracyRadius }

fun locationPrecisionRestriction(enabled: Boolean, preciseAuthorization: Boolean, accuracyMeters: Double): LocationPrecisionRestriction? = when {
    !enabled -> null
    !preciseAuthorization -> LocationPrecisionRestriction.ApproximateAuthorization
    !accuracyMeters.isFinite() || accuracyMeters <= 0.0 -> LocationPrecisionRestriction.UnknownAccuracy
    accuracyMeters > 30.0 -> LocationPrecisionRestriction.ExcessiveAccuracyRadius
    else -> null
}
