package com.saschl.cameragps

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class LauncherIconResourcesTest {
    // Gradle runs app unit tests with the module directory as the working directory.
    private val resources = File("src/main/res")

    @Test
    fun adaptiveIconReferencesAllThreeLayers() {
        val icon = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(resources.resolve("mipmap-anydpi/ic_launcher.xml"))
            .documentElement

        assertEquals("adaptive-icon", icon.tagName)
        val androidNamespace = "http://schemas.android.com/apk/res/android"
        for (layer in listOf("background", "foreground", "monochrome")) {
            val layers = icon.getElementsByTagName(layer)
            assertEquals("Expected one $layer layer", 1, layers.length)
            val drawable = (layers.item(0) as Element).getAttributeNS(androidNamespace, "drawable")
            assertEquals("@drawable/ic_launcher_$layer", drawable)
        }

        for (layer in listOf("background", "monochrome")) {
            val path = "drawable/ic_launcher_$layer.xml"
            assertTrue("Missing $path", resources.resolve(path).isFile)
        }
        for (density in listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")) {
            val path = "drawable-$density/ic_launcher_foreground.png"
            assertTrue("Missing $path", resources.resolve(path).isFile)
        }
        assertFalse(
            "The old vector must not compete with the bitmap foreground",
            resources.resolve("drawable/ic_launcher_foreground.xml").exists(),
        )
    }
}
