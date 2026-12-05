package app.sidereply

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayAutoStartTest {

    @Test
    fun startsWhenTheAppOpensAndTheBubbleIsOff() {
        assertTrue(
            OverlayAutoStart.shouldStart(
                serviceRunning = false,
                startInFlight = false,
                stoppedUntilNextOpen = false,
                suppressedAfterFailure = false,
            ),
        )
    }

    @Test
    fun doesNotStartAgainWhileTheBubbleIsAlreadyRunning() {
        assertFalse(
            OverlayAutoStart.shouldStart(
                serviceRunning = true,
                startInFlight = false,
                stoppedUntilNextOpen = false,
                suppressedAfterFailure = false,
            ),
        )
    }

    @Test
    fun doesNotStartTwiceWhileAStartIsAlreadyInFlight() {
        assertFalse(
            OverlayAutoStart.shouldStart(
                serviceRunning = false,
                startInFlight = true,
                stoppedUntilNextOpen = false,
                suppressedAfterFailure = false,
            ),
        )
    }

    @Test
    fun respectsAStopUntilTheAppIsOpenedAgain() {
        assertFalse(
            OverlayAutoStart.shouldStart(
                serviceRunning = false,
                startInFlight = false,
                stoppedUntilNextOpen = true,
                suppressedAfterFailure = false,
            ),
        )
    }

    @Test
    fun doesNotRetryImmediatelyAfterAFailedStart() {
        assertFalse(
            OverlayAutoStart.shouldStart(
                serviceRunning = false,
                startInFlight = false,
                stoppedUntilNextOpen = false,
                suppressedAfterFailure = true,
            ),
        )
    }
}
