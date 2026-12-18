package com.severcontrol.ui

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

/** What the window looks like. [hingeLeft]/[hingeRight] (dp) are set when a vertical fold splits the screen into two panes. */
data class LayoutInfo(val wide: Boolean, val hingeLeft: Float? = null, val hingeRight: Float? = null, val tabletop: Boolean = false, val hingeTopFraction: Float? = null)

object Adaptive {
    const val WIDE_DP = 600
    /** Wide when there is room for two panes, or a fold physically separates the screen. */
    fun isWide(widthDp: Int, foldSeparates: Boolean) = widthDp >= WIDE_DP || foldSeparates

    /** Share of the window height above a horizontal hinge, clamped so neither half collapses. Null if unusable. */
    fun tabletopFraction(hingeTopDp: Float, windowHeightDp: Float): Float? =
        if (windowHeightDp <= 0f || hingeTopDp <= 0f || hingeTopDp >= windowHeightDp) null else (hingeTopDp / windowHeightDp).coerceIn(0.25f, 0.75f)

    /** Pane widths for a vertical hinge. Panes never draw under the hinge. Returns null when there is no usable hinge. */
    fun split(totalDp: Float, hingeLeft: Float?, hingeRight: Float?): Pair<Float, Float>? {
        if (hingeLeft == null || hingeRight == null || hingeLeft <= 0f || hingeRight >= totalDp || hingeRight < hingeLeft) return null
        return hingeLeft to (totalDp - hingeRight)
    }
}

@Composable
fun rememberLayoutInfo(): LayoutInfo {
    val activity = LocalContext.current as? Activity
    val cfg = LocalConfiguration.current
    val density = LocalDensity.current
    var fold by remember { mutableStateOf<FoldingFeature?>(null) }
    if (activity != null) LaunchedEffect(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info -> fold = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull() }
    }
    val f = fold
    val vertical = f != null && f.orientation == FoldingFeature.Orientation.VERTICAL
    val separates = f != null && f.isSeparating
    val wide = Adaptive.isWide(cfg.screenWidthDp, separates && vertical)
    val tabletop = f != null && f.state == FoldingFeature.State.HALF_OPENED && f.orientation == FoldingFeature.Orientation.HORIZONTAL
    val topFrac = if (tabletop && f != null) with(density) { Adaptive.tabletopFraction(f.bounds.top.toDp().value, cfg.screenHeightDp.toFloat()) } else null
    return if (f != null && separates && vertical) with(density) { LayoutInfo(wide, f.bounds.left.toDp().value, f.bounds.right.toDp().value, tabletop) } else LayoutInfo(wide, tabletop = tabletop, hingeTopFraction = topFrac)
}

/** Two panes side by side, split around the hinge when there is one. */
@Composable
fun TwoPane(info: LayoutInfo, totalWidth: Dp, left: @Composable () -> Unit, right: @Composable () -> Unit) {
    val split = Adaptive.split(totalWidth.value, info.hingeLeft, info.hingeRight)
    Row(Modifier.fillMaxSize()) {
        if (split != null) {
            Box(Modifier.width(split.first.dp).fillMaxHeight()) { left() }
            Spacer(Modifier.width((totalWidth.value - split.first - split.second).dp))
            Box(Modifier.width(split.second.dp).fillMaxHeight()) { right() }
        } else {
            Box(Modifier.weight(0.4f).fillMaxHeight()) { left() }
            Box(Modifier.weight(0.6f).fillMaxHeight()) { right() }
        }
    }
}
