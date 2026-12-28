package com.cashu.me.ui.components

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A sheet on its way from 200 px down to the bottom of a 2,200 px screen. */
class UntilArrivalTest {
    /** Material's slow spatial spring, the one the app's sheets close on. */
    private val closing = spring<Float>(dampingRatio = 0.8f, stiffness = 200f)

    private fun slide(spec: FiniteAnimationSpec<Float>, velocity: Float = 0f) =
        TargetBasedAnimation(spec, Float.VectorConverter, initialValue = 200f, targetValue = 2_200f, initialVelocity = velocity)

    private val TargetBasedAnimation<Float, *>.millis get() = durationNanos / 1_000_000

    @Test
    fun theSlideIsOverWhenTheSheetIsOffTheScreen() {
        assertTrue("The spring alone settles out of sight", slide(closing).millis > 1_000)
        assertEquals(295f, slide(UntilArrival(closing)).millis.toFloat(), 5f)
    }

    @Test
    fun everythingThatShowsIsTheSpringsOwnMotion() {
        val whole = slide(closing)
        val cut = slide(UntilArrival(closing))

        for (time in 0 until cut.durationNanos step 8_000_000) {
            val offset = cut.getValueFromNanos(time)
            assertEquals(whole.getValueFromNanos(time), offset, 0f)
            assertTrue("On the screen until the end", offset < 2_200f)
        }
        assertEquals(2_200f, cut.getValueFromNanos(cut.durationNanos), 0f)
    }

    @Test
    fun aSheetAlreadyMovingArrivesSooner() {
        assertTrue(slide(UntilArrival(closing), velocity = 6_000f).millis < slide(UntilArrival(closing)).millis)
    }

    @Test
    fun aSpringThatNeverPassesItsTargetKeepsItsLength() {
        val calm = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 200f)

        assertEquals(slide(calm).durationNanos, slide(UntilArrival(calm)).durationNanos)
    }
}
