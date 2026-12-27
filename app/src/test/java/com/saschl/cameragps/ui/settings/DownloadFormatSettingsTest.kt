package com.saschl.cameragps.ui.settings

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DownloadFormatSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun englishLabelAndDescription() {
        compose.setContent { CameraGpsTheme { DownloadFormatSettingsRows() } }
        compose.onNodeWithText("All originals").assertExists()
        compose.onNodeWithText("Every original file of the photo (JPG, HEIF and RAW).").assertExists()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun chineseLabelAndDescription() {
        compose.setContent { CameraGpsTheme { DownloadFormatSettingsRows() } }
        compose.onNodeWithText("全部原件").assertExists()
        compose.onNodeWithText("下载照片的全部原始文件（JPG、HEIF 与 RAW）。").assertExists()
    }
}
