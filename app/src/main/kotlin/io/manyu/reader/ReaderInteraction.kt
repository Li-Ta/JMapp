package io.manyu.reader

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun ReaderSessionEffects(session: ReaderSession, lockRotation: Boolean, onClose: () -> Unit) {
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val close by rememberUpdatedState(onClose)
    DisposableEffect(activity, lockRotation) {
        val original = activity?.requestedOrientation
        if (activity != null && lockRotation) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        }
        onDispose {
            if (activity != null && lockRotation && original != null) activity.requestedOrientation = original
        }
    }
    val deadline = session.sleepUntil
    LaunchedEffect(lifecycle, deadline) {
        if (deadline == 0L) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (session.sleepUntil == deadline) {
                session.autoScrolling = false
                session.setTimer(0)
                close()
            }
        }
    }
}

internal class ReaderDirectionGuard(private val mode: ReaderMode) : NestedScrollConnection {
    private fun reverse(x: Float, y: Float): Boolean = when (mode) {
        ReaderMode.HorizontalRtl -> x < 0f
        ReaderMode.Horizontal -> x > 0f
        ReaderMode.Vertical -> y > 0f
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && reverse(available.x, available.y)) available else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity =
        if (reverse(available.x, available.y)) available else Velocity.Zero
}

@Composable
internal fun ReaderPreview(page: MangaPage, number: Int, modifier: Modifier) {
    val width = with(LocalDensity.current) { 96.dp.roundToPx().coerceAtMost(240) }
    var image by remember(page) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(page) { mutableStateOf(false) }
    LaunchedEffect(page, width) {
        // Scrubbing over many pages should only request a thumbnail after a short pause.
        delay(140)
        try {
            image = page.load(width)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        }
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = Color(0xEA17211F), contentColor = Color.White,
        modifier = modifier,
    ) {
        Column(
            Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.size(96.dp, 124.dp), contentAlignment = Alignment.Center) {
                val ready = image
                when {
                    ready != null -> Image(ready.asImageBitmap(), null, Modifier.matchParentSize())
                    failed -> Text("预览不可用", style = MaterialTheme.typography.labelSmall)
                    else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
            Text("第 $number 页", style = MaterialTheme.typography.labelMedium)
        }
    }
}
