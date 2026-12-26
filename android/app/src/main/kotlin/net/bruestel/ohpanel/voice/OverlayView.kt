package net.bruestel.ohpanel.voice

import android.content.Context
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import android.util.DisplayMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.withContext
import net.bruestel.ohpanel.panel.PanelConfig
import net.bruestel.ohpanel.screen.Design
import net.bruestel.ohpanel.screen.Format
import net.bruestel.ohpanel.screen.Geo
import net.bruestel.ohpanel.screen.Theme
import net.bruestel.ohpanel.screen.WithGeo

/** A window's Compose content in OHpanel's look, over whatever is in front: its design, the theme of its background, the screen's scale. */
class OverlayView(context: Context, content: @Composable (Theme) -> Unit) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val owner = Owner().also { it.start() }
    val view = ComposeView(context).apply {
        setViewTreeLifecycleOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
        setContent {
            val design = produceState(if (Design.ready) Design.get(context) else null) {
                if (value == null) value = withContext(Dispatchers.IO) { Design.get(context) }
            }.value ?: return@setContent
            val config by PanelConfig.current.collectAsState()
            val display = Format.obj(config, "display")
            val background = Format.str(display, "background", design.defaultBackground)
            val theme = remember(background, display) { design.theme(background).with(display) }
            // the whole screen's scale, as OHpanel's pages have it (this window may be smaller)
            val geo = remember {
                val dm = DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }
                Geo(dm.widthPixels, dm.heightPixels, dm.density, context.resources.configuration.fontScale)
            }
            WithGeo(geo, design) { content(theme) }
        }
    }

    /** Its window taken away. */
    fun stop() = owner.stop()

    /** What Compose needs of a window that is no activity's: a lifecycle (resumed while shown), saved state. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val life = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = life
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        fun start() { saved.performRestore(null); life.currentState = Lifecycle.State.RESUMED }
        fun stop() { life.currentState = Lifecycle.State.DESTROYED }
    }
}
