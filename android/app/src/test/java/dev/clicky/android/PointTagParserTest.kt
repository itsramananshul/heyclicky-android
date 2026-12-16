package dev.clicky.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PointTagParserTest {

    @Test
    fun parsesCoordinateAndLabelAndStripsTagFromSpokenText() {
        val parseResult = PointTagParser.parse("tap display up near the top. [POINT:260,612:display]")
        assertEquals("tap display up near the top.", parseResult.spokenText)
        assertEquals(ScreenshotPixelCoordinate(260.0, 612.0), parseResult.coordinate)
        assertEquals("display", parseResult.elementLabel)
    }

    @Test
    fun pointNoneHasNoCoordinate() {
        val parseResult = PointTagParser.parse("an api is a menu for programs. [POINT:none]")
        assertEquals("an api is a menu for programs.", parseResult.spokenText)
        assertNull(parseResult.coordinate)
        assertNull(parseResult.elementLabel)
    }

    @Test
    fun doneTagFinishesTheTaskAndIsNotSpoken() {
        val parseResult = PointTagParser.parse("you're all set, seven am is on. [DONE]")
        assertEquals("you're all set, seven am is on.", parseResult.spokenText)
        assertTrue(parseResult.isTaskFinished)
        assertNull(parseResult.coordinate)
    }

    @Test
    fun pointingIsNotAFinishedTask() {
        assertFalse(PointTagParser.parse("tap the plus. [POINT:288,1003:add alarm]").isTaskFinished)
        assertFalse(PointTagParser.parse("an api is a menu. [POINT:none]").isTaskFinished)
    }

    @Test
    fun replyWithoutTagIsSpokenAsIs() {
        val parseResult = PointTagParser.parse("hey there")
        assertEquals("hey there", parseResult.spokenText)
        assertNull(parseResult.coordinate)
    }

    @Test
    fun acceptsCoordinateWithoutLabelAndWithSpaces() {
        val parseResult = PointTagParser.parse("right there [POINT:10 , 20]\n")
        assertEquals(ScreenshotPixelCoordinate(10.0, 20.0), parseResult.coordinate)
        assertNull(parseResult.elementLabel)
    }

    @Test
    fun ignoresMacScreenSuffixAndAcceptsDecimals() {
        val parseResult = PointTagParser.parse("over here [POINT:400.5,300:terminal:screen2]")
        assertEquals(ScreenshotPixelCoordinate(400.5, 300.0), parseResult.coordinate)
        assertEquals("terminal", parseResult.elementLabel)
    }

    @Test
    fun tagInTheMiddleOfTheReplyIsNotTreatedAsPointing() {
        val parseResult = PointTagParser.parse("the tag looks like [POINT:1,2:x] and then more words")
        assertNull(parseResult.coordinate)
    }

    @Test
    fun reasoningBlocksAreNeverSpoken() {
        val parseResult = PointTagParser.parse("<think>the user wants wifi</think>tap wi-fi. [POINT:5,6:wi-fi]")
        assertEquals("tap wi-fi.", parseResult.spokenText)
        assertEquals("wi-fi", parseResult.elementLabel)
    }

    @Test
    fun mapsScreenshotPixelsToScreenPixels() {
        val screenPoint = ScreenshotToScreenCoordinateMapper.mapToScreen(
            screenshotCoordinate = ScreenshotPixelCoordinate(288.0, 640.0),
            screenshotWidthInPixels = 576,
            screenshotHeightInPixels = 1280,
            screenWidthInPixels = 1080,
            screenHeightInPixels = 2400,
        )
        assertEquals(540f, screenPoint.x, 0.01f)
        assertEquals(1200f, screenPoint.y, 0.01f)
    }

    @Test
    fun clampsCoordinatesOutsideTheScreenshot() {
        val screenPoint = ScreenshotToScreenCoordinateMapper.mapToScreen(
            screenshotCoordinate = ScreenshotPixelCoordinate(9999.0, 9999.0),
            screenshotWidthInPixels = 576,
            screenshotHeightInPixels = 1280,
            screenWidthInPixels = 1080,
            screenHeightInPixels = 2400,
        )
        assertEquals(1080f, screenPoint.x, 0.01f)
        assertEquals(2400f, screenPoint.y, 0.01f)
    }
}
