package com.sasch.cameragps.sharednew.whatsnew

import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.whats_new_103_build
import cameragps.sharednew.generated.resources.whats_new_102_build
import cameragps.sharednew.generated.resources.whats_new_101_build
import cameragps.sharednew.generated.resources.whats_new_0120_backdrop
import cameragps.sharednew.generated.resources.whats_new_0130_scene
import cameragps.sharednew.generated.resources.whats_new_0130_island
import cameragps.sharednew.generated.resources.whats_new_0130_tools
import cameragps.sharednew.generated.resources.whats_new_0130_refine
import cameragps.sharednew.generated.resources.whats_new_0140_pages
import cameragps.sharednew.generated.resources.whats_new_0140_remote
import cameragps.sharednew.generated.resources.whats_new_0141_bar
import cameragps.sharednew.generated.resources.whats_new_0141_identity
import cameragps.sharednew.generated.resources.whats_new_0141_menus
import cameragps.sharednew.generated.resources.whats_new_0141_taps
import cameragps.sharednew.generated.resources.whats_new_0150_notice
import cameragps.sharednew.generated.resources.whats_new_0150_title
import cameragps.sharednew.generated.resources.whats_new_0150_battery
import cameragps.sharednew.generated.resources.whats_new_0150_sounds
import cameragps.sharednew.generated.resources.whats_new_0150_startup
import cameragps.sharednew.generated.resources.whats_new_0150_viewer
import cameragps.sharednew.generated.resources.whats_new_0150_info
import cameragps.sharednew.generated.resources.whats_new_0151_back
import cameragps.sharednew.generated.resources.whats_new_0151_cancel
import cameragps.sharednew.generated.resources.whats_new_0151_glass
import cameragps.sharednew.generated.resources.whats_new_0151_password
import cameragps.sharednew.generated.resources.whats_new_0151_photos
import cameragps.sharednew.generated.resources.whats_new_0151_viewfinder
import cameragps.sharednew.generated.resources.whats_new_0151_welcome
import cameragps.sharednew.generated.resources.whats_new_0142_notice
import cameragps.sharednew.generated.resources.whats_new_0142_words
import cameragps.sharednew.generated.resources.whats_new_0120_flight
import cameragps.sharednew.generated.resources.whats_new_0120_motion
import cameragps.sharednew.generated.resources.whats_new_0120_motion_setting
import cameragps.sharednew.generated.resources.whats_new_0110_camera_identity
import cameragps.sharednew.generated.resources.whats_new_0110_connect_row
import cameragps.sharednew.generated.resources.whats_new_0110_glass
import cameragps.sharednew.generated.resources.whats_new_0110_theme
import cameragps.sharednew.generated.resources.whats_new_0100_camera_left
import cameragps.sharednew.generated.resources.whats_new_0100_jpg_only
import cameragps.sharednew.generated.resources.whats_new_0100_receipts
import cameragps.sharednew.generated.resources.whats_new_0100_request_owner
import cameragps.sharednew.generated.resources.whats_new_162_notifications
import cameragps.sharednew.generated.resources.whats_new_162_time
import cameragps.sharednew.generated.resources.whats_new_090_device_page
import cameragps.sharednew.generated.resources.whats_new_090_link_timeout
import cameragps.sharednew.generated.resources.whats_new_170_wifi_remote
import cameragps.sharednew.generated.resources.whats_new_171_rx0
import cameragps.sharednew.generated.resources.whats_new_171_zv1
import cameragps.sharednew.generated.resources.whats_new_0152_handoff
import cameragps.sharednew.generated.resources.whats_new_0153_slide
import cameragps.sharednew.generated.resources.whats_new_0160_titles
import cameragps.sharednew.generated.resources.whats_new_0160_photos
import cameragps.sharednew.generated.resources.whats_new_0160_tools
import cameragps.sharednew.generated.resources.whats_new_0160_feedback
import cameragps.sharednew.generated.resources.whats_new_0161_slide
import cameragps.sharednew.generated.resources.whats_new_0161_flight
import cameragps.sharednew.generated.resources.whats_new_0161_logs
import cameragps.sharednew.generated.resources.whats_new_0162_slide
import cameragps.sharednew.generated.resources.whats_new_0163_first_frame
import cameragps.sharednew.generated.resources.whats_new_0163_time
import cameragps.sharednew.generated.resources.whats_new_0163_revoked
import cameragps.sharednew.generated.resources.whats_new_0163_cancel
import org.jetbrains.compose.resources.StringResource

data class ReleaseNotes(val version: String, val highlights: List<StringResource>)

/** Add an entry and localized strings when shipping a release with user-facing changes. */
object ReleaseNotesCatalog {
    fun forVersion(version: String): ReleaseNotes? =
        when (version.removePrefix("v")) {
            "1.0.3" -> ReleaseNotes(
                version = "1.0.3",
                highlights = listOf(Res.string.whats_new_103_build),
            )
            "1.0.2" -> ReleaseNotes(
                version = "1.0.2",
                highlights = listOf(Res.string.whats_new_102_build),
            )
            "1.0.1" -> ReleaseNotes(
                version = "1.0.1",
                highlights = listOf(Res.string.whats_new_101_build),
            )
            "0.16.3" -> ReleaseNotes(
                version = "0.16.3",
                highlights = buildList {
                    add(Res.string.whats_new_0163_first_frame)
                    add(Res.string.whats_new_0163_time)
                    add(Res.string.whats_new_0163_revoked)
                    add(Res.string.whats_new_0163_cancel)
                },
            )
            "0.16.2" -> ReleaseNotes(
                version = "0.16.2",
                highlights = buildList {
                    add(Res.string.whats_new_0162_slide)
                },
            )
            "0.16.1" -> ReleaseNotes(
                version = "0.16.1",
                highlights = buildList {
                    add(Res.string.whats_new_0161_slide)
                    add(Res.string.whats_new_0161_flight)
                    add(Res.string.whats_new_0161_logs)
                },
            )
            "0.16.0" -> ReleaseNotes(
                version = "0.16.0",
                highlights = buildList {
                    add(Res.string.whats_new_0160_titles)
                    add(Res.string.whats_new_0160_photos)
                    add(Res.string.whats_new_0160_tools)
                    add(Res.string.whats_new_0160_feedback)
                },
            )
            "0.15.3" -> ReleaseNotes(
                version = "0.15.3",
                highlights = buildList {
                    add(Res.string.whats_new_0153_slide)
                },
            )
            "0.15.2" -> ReleaseNotes(
                version = "0.15.2",
                highlights = buildList {
                    add(Res.string.whats_new_0152_handoff)
                },
            )
            "0.15.1" -> ReleaseNotes(
                version = "0.15.1",
                highlights = buildList {
                    add(Res.string.whats_new_0151_cancel)
                    add(Res.string.whats_new_0151_password)
                    add(Res.string.whats_new_0151_back)
                    add(Res.string.whats_new_0151_viewfinder)
                    add(Res.string.whats_new_0151_welcome)
                    add(Res.string.whats_new_0151_glass)
                    add(Res.string.whats_new_0151_photos)
                },
            )
            "0.15.0" -> ReleaseNotes(
                version = "0.15.0",
                highlights = buildList {
                    add(Res.string.whats_new_0150_notice)
                    add(Res.string.whats_new_0150_title)
                    add(Res.string.whats_new_0150_battery)
                    add(Res.string.whats_new_0150_sounds)
                    add(Res.string.whats_new_0150_startup)
                    add(Res.string.whats_new_0150_info)
                    add(Res.string.whats_new_0150_viewer)
                },
            )
            "0.14.2" -> ReleaseNotes(
                version = "0.14.2",
                highlights = buildList {
                    add(Res.string.whats_new_0142_notice)
                    add(Res.string.whats_new_0142_words)
                },
            )
            "0.14.1" -> ReleaseNotes(
                version = "0.14.1",
                highlights = buildList {
                    add(Res.string.whats_new_0141_bar)
                    add(Res.string.whats_new_0141_identity)
                    add(Res.string.whats_new_0141_menus)
                    add(Res.string.whats_new_0141_taps)
                },
            )
            "0.14.0" -> ReleaseNotes(
                version = "0.14.0",
                highlights = buildList {
                    add(Res.string.whats_new_0140_pages)
                    add(Res.string.whats_new_0140_remote)
                },
            )
            "0.13.0" -> ReleaseNotes(
                version = "0.13.0",
                highlights = buildList {
                    add(Res.string.whats_new_0130_scene)
                    add(Res.string.whats_new_0130_island)
                    add(Res.string.whats_new_0130_tools)
                    add(Res.string.whats_new_0130_refine)
                },
            )

            "0.12.0" -> ReleaseNotes(
                version = "0.12.0",
                highlights = buildList {
                    add(Res.string.whats_new_0120_motion)
                    add(Res.string.whats_new_0120_backdrop)
                    add(Res.string.whats_new_0120_flight)
                    add(Res.string.whats_new_0120_motion_setting)
                },
            )

            "0.11.0" -> ReleaseNotes(
                version = "0.11.0",
                highlights = buildList {
                    add(Res.string.whats_new_0110_theme)
                    add(Res.string.whats_new_0110_glass)
                    add(Res.string.whats_new_0110_camera_identity)
                    add(Res.string.whats_new_0110_connect_row)
                },
            )

            "0.10.0" -> ReleaseNotes(
                version = "0.10.0",
                highlights = buildList {
                    add(Res.string.whats_new_0100_receipts)
                    add(Res.string.whats_new_0100_camera_left)
                    add(Res.string.whats_new_0100_request_owner)
                    add(Res.string.whats_new_0100_jpg_only)
                },
            )

            "0.9.0" -> ReleaseNotes(
                version = "0.9.0",
                highlights = buildList {
                    add(Res.string.whats_new_090_device_page)
                    add(Res.string.whats_new_090_link_timeout)
                },
            )

            "1.7.1" -> ReleaseNotes(
                version = "1.7.1",
                highlights = buildList {
                    add(Res.string.whats_new_171_zv1)
                    add(Res.string.whats_new_171_rx0)
                },
            )

            "1.7.0" -> ReleaseNotes(
                version = "1.7.0",
                highlights = listOf(Res.string.whats_new_170_wifi_remote),
            )

            "1.6.2" -> ReleaseNotes(
                version = "1.6.2",
                highlights = buildList {
                    add(Res.string.whats_new_162_time)
                    add(Res.string.whats_new_162_notifications)
                },
            )

            else -> null
        }
}

object WhatsNewPolicy {
    // Numeric comparison prevents a downgrade (or a build of the same release)
    // from showing notes again. Both apps use numeric marketing versions.
    fun isNewer(current: String, previous: String?): Boolean {
        fun parts(value: String): List<Int>? = value.removePrefix("v").split('.').map {
            it.toIntOrNull()?.takeIf { part -> part >= 0 } ?: return null
        }

        val currentParts = parts(current) ?: return false
        val previousParts = previous?.let(::parts) ?: return true
        for (index in 0 until maxOf(currentParts.size, previousParts.size)) {
            val comparison = (currentParts.getOrNull(index) ?: 0)
                .compareTo(previousParts.getOrNull(index) ?: 0)
            if (comparison != 0) return comparison > 0
        }
        return false
    }

    fun shouldShow(
        current: String,
        previous: String?,
        firstLaunch: Boolean,
        hasNotes: Boolean
    ): Boolean =
        !firstLaunch && hasNotes && isNewer(current, previous)
}
