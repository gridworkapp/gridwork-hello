// GridWork Hello: a small counter, and the first official GridWork plugin.
//
// It shows one of everything a plugin can bring:
//   - a Settings page with a saved setting (how much one tap adds),
//   - a line in Settings > Status,
//   - a Home widget (tap it to count),
//   - a button for the Quick routines widget,
//   - a full tab (hidden until the user turns it on).
//
// The app draws every card, tile and page frame; you only fill the inside. Use GridWorkUi for text,
// buttons, colors and spacing, so your plugin matches the dashboard and its color theme.
// The plugin's name, version and description come from plugin.properties, not from here.
package com.gridwork.hello

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.gridwork.plugin.GridWorkPlugin
import com.gridwork.plugin.GridWorkUi
import com.gridwork.plugin.PluginHost
import com.gridwork.plugin.PluginIcon
import com.gridwork.plugin.PluginStorage
import com.gridwork.plugin.StatusLine
import com.gridwork.plugin.WidgetSize

// The app calls this class (it is the "entry" in plugin.properties). Keep the empty constructor.
class HelloPlugin : GridWorkPlugin() {
    // Register everything here. Anything registered after setup() returns is ignored.
    override fun setup(host: PluginHost) {
        val counter = Counter(host.storage)

        host.settings { SettingsPage(counter) }
        host.status { listOf(StatusLine("Count", counter.count.toString())) }
        // Never change these ids ("counter", "counter.add") after a release: users' layouts save them.
        host.widget("counter", "Counter", setOf(WidgetSize.Small, WidgetSize.Wide)) { _, _ -> Widget(counter) }
        host.tab("counter", "Counter") { Page(counter) }
        host.button("counter.add", "Count", PluginIcon.Bolt) {
            counter.add() // runs off the main thread; return true if it worked
            true
        }
    }
}

// The count and the step: saved in the plugin's private storage, and Compose state so that
// everything showing them updates at once.
private class Counter(private val storage: PluginStorage) {
    var count by mutableIntStateOf(storage.getInt("count", 0))
        private set
    var step by mutableIntStateOf(storage.getInt("step", 1))
        private set

    @Synchronized
    fun add() = save(nextCount(count, step))

    @Synchronized
    fun reset() = save(0)

    fun chooseStep(value: Int) {
        step = value
        storage.putInt("step", value)
    }

    private fun save(value: Int) {
        count = value
        storage.putInt("count", value)
    }
}

@Composable
private fun SettingsPage(counter: Counter) {
    Column(verticalArrangement = Arrangement.spacedBy(GridWorkUi.spacing.medium)) {
        GridWorkUi.Text("One tap adds")
        Row(horizontalArrangement = Arrangement.spacedBy(GridWorkUi.spacing.small)) {
            for (choice in listOf(1, 5, 10)) {
                // The gold button marks the current choice.
                if (choice == counter.step) {
                    GridWorkUi.GoldButton("$choice") { counter.chooseStep(choice) }
                } else {
                    GridWorkUi.Button("$choice") { counter.chooseStep(choice) }
                }
            }
        }
    }
}

@Composable
private fun Widget(counter: Counter) {
    Column(
        Modifier.fillMaxSize().clickable { counter.add() },
        verticalArrangement = Arrangement.spacedBy(GridWorkUi.spacing.small),
    ) {
        GridWorkUi.Text("${counter.count}", GridWorkUi.colors.accent, GridWorkUi.textSizes.headline)
        GridWorkUi.Text("Tap to count", GridWorkUi.colors.textMuted, GridWorkUi.textSizes.small)
    }
}

@Composable
private fun Page(counter: Counter) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GridWorkUi.spacing.large)) {
        GridWorkUi.Text("${counter.count}", GridWorkUi.colors.accent, GridWorkUi.textSizes.display)
        Row(horizontalArrangement = Arrangement.spacedBy(GridWorkUi.spacing.medium)) {
            GridWorkUi.GoldButton("Add ${counter.step}") { counter.add() }
            GridWorkUi.Button("Reset") { counter.reset() }
        }
    }
}
