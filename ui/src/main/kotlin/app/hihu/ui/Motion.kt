package app.hihu.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring

/**
 * How things move in Hihu. Springs, as they take over the speed of the finger and turn around
 * without a jerk when a move is undone half way. A move in pixels ends within [PIXEL] of its place:
 * a spring left to come closer runs on for many frames nobody can see.
 */
object Motion {
    /** Close enough to the end of a move to stop. */
    const val PIXEL = 0.5f

    /** Something let go that settles in its place, with barely a swing past it. */
    fun <T> settle(visibilityThreshold: T? = null): FiniteAnimationSpec<T> = spring(dampingRatio = 0.85f, stiffness = 500f, visibilityThreshold = visibilityThreshold)

    /** A screen or a cover that moves in or out of view. */
    fun <T> move(visibilityThreshold: T? = null): FiniteAnimationSpec<T> = spring(Spring.DampingRatioNoBouncy, stiffness = 600f, visibilityThreshold = visibilityThreshold)

    /** The lyrics moving on to the next line, slow enough for the eye to follow. */
    fun scroll(): FiniteAnimationSpec<Float> = spring(Spring.DampingRatioNoBouncy, stiffness = 120f, visibilityThreshold = PIXEL)

    /** Colours and fades. */
    fun <T> fade(): FiniteAnimationSpec<T> = spring(Spring.DampingRatioNoBouncy, stiffness = 700f)
}
