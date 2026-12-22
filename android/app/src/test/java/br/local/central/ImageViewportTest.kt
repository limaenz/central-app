package br.local.central

import org.junit.Assert.*
import org.junit.Test

class ImageViewportTest {
    @Test fun fitsLandscapeScreenshotOnPhoneAndCentersShortAxis() {
        val viewport = ImageViewport(1080, 2340, 720, 360)
        assertEquals(1.5f, viewport.fit, 0.001f)
        val zoomed = viewport.transform(ImagePose(), 2f, 810f, 1200f, panY = 800f)
        assertEquals(ImagePose(2f, -270f, 0f), zoomed)
        assertEquals(ImagePose(2f, 540f, 0f), viewport.transform(zoomed, 2f, panX = 3000f))
        assertEquals(ImagePose(), viewport.transform(zoomed, 0.1f, panX = 40f))
    }

    @Test fun tallImageInWideWindowPansOnlyOnScrollableAxes() {
        val viewport = ImageViewport(1800, 900, 360, 1440)
        val zoomed = viewport.transform(ImagePose(), 10f, panX = 999f, panY = -5000f)
        assertEquals(ImagePose(MaxImageZoom, 0f, -2250f), zoomed)
        assertEquals(zoomed, viewport.transform(zoomed, 12f, 800f, 300f))
    }

    @Test fun pinchUsesThePreviousFocusPointAndAddsFingerMovement() {
        val viewport = ImageViewport(800, 800, 1600, 1600)
        val next = viewport.transform(ImagePose(2f, -100f, 50f), 3f, 600f, 300f, 12f, -15f)
        assertEquals(ImagePose(3f, -238f, 110f), next)
    }
}
