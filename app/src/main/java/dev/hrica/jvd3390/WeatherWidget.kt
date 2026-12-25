package dev.hrica.jvd3390

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Home-screen widgets for the Tuya weather station. Each provider has a
 * fixed layout (the launcher on some devices never reports real cell sizes
 * to Glance, so size-based switching is unreliable):
 *  - [WeatherWidget]         landscape 4x2: titles, temps, humidity, comfort
 *  - [WeatherWidgetCompact]  strip 4x1:     four big numbers only
 *  - [WeatherWidgetTall]     portrait 2x4:  stacked rows with titles
 * Tap refreshes. Unconfigured widgets open the settings activity.
 */

private object WidgetColors {
    val background = ColorProvider(R.color.widget_background)
    val text = ColorProvider(R.color.widget_text)
}

enum class WidgetLayout { FULL, COMPACT, TALL }

class WeatherWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val state by TuyaSettingsStore.widgetStateFlow(context)
                .collectAsState(initial = WidgetUiState())
            GlanceTheme { WidgetRoot(WidgetLayout.FULL, state) }
        }
    }
}

class WeatherWidgetCompact : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val state by TuyaSettingsStore.widgetStateFlow(context)
                .collectAsState(initial = WidgetUiState())
            GlanceTheme { WidgetRoot(WidgetLayout.COMPACT, state) }
        }
    }
}

class WeatherWidgetTall : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val state by TuyaSettingsStore.widgetStateFlow(context)
                .collectAsState(initial = WidgetUiState())
            GlanceTheme { WidgetRoot(WidgetLayout.TALL, state) }
        }
    }
}

abstract class BaseWeatherWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        syncPolling(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        syncPolling(context)
    }

    private fun syncPolling(context: Context) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TuyaWidgetWorker.syncPeriodicRefresh(context)
            } finally {
                pendingResult.finish()
            }
        }
    }
}

class WeatherWidgetReceiver : BaseWeatherWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WeatherWidget()
}

class WeatherWidgetCompactReceiver : BaseWeatherWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WeatherWidgetCompact()
}

class WeatherWidgetTallReceiver : BaseWeatherWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WeatherWidgetTall()
}

class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        TuyaWidgetWorker.refreshNow(context)
    }
}

/** Push fresh state to every placed instance of every variant. */
suspend fun updateAllWeatherWidgets(context: Context) {
    WeatherWidget().updateAll(context)
    WeatherWidgetCompact().updateAll(context)
    WeatherWidgetTall().updateAll(context)
}

@Composable
private fun WidgetRoot(layout: WidgetLayout, state: WidgetUiState) {
    val base = GlanceModifier
        .fillMaxSize()
        .background(WidgetColors.background)
        .cornerRadius(12.dp)
    if (!state.isLoaded) {
        Column(
            modifier = base.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = "Loading…", style = TextStyle(color = WidgetColors.text, fontSize = 14.sp))
        }
        return
    }
    if (!state.configured) {
        Column(
            modifier = base
                .clickable(actionStartActivity<MainActivity>())
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = "JVD3390", style = TextStyle(color = WidgetColors.text, fontWeight = FontWeight.Bold, fontSize = 18.sp))
            Text(text = "Tap to set up", style = TextStyle(color = WidgetColors.text, fontSize = 14.sp))
        }
        return
    }
    val snapshot = state.snapshotJson?.let { runCatching { parseSnapshotJson(it) }.getOrNull() }
    Column(
        modifier = base
            .clickable(actionRunCallback<RefreshWidgetAction>())
            .padding(if (layout == WidgetLayout.TALL) 12.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = if (layout == WidgetLayout.COMPACT) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        when {
            snapshot == null -> Text(
                text = "Waiting for data… tap to refresh",
                style = TextStyle(color = WidgetColors.text, fontSize = 15.sp),
            )
            layout == WidgetLayout.COMPACT -> CompactRow(snapshot)
            layout == WidgetLayout.TALL -> ColumnMetric(snapshot)
            else -> RowMetricColumns(snapshot)
        }
    }
}
/** Strip layout: four big numbers, humidity beneath each temp, no titles. */
@Composable
private fun CompactRow(snapshot: WeatherSnapshot) {
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactMetric(snapshot.indoor, GlanceModifier.defaultWeight(), bold = true)
        CompactMetric(snapshot.outdoor1, GlanceModifier.defaultWeight())
        CompactMetric(snapshot.outdoor2, GlanceModifier.defaultWeight())
        CompactMetric(snapshot.outdoor3, GlanceModifier.defaultWeight())
    }
}

@Composable
private fun CompactMetric(reading: Reading, modifier: GlanceModifier, bold: Boolean = false) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = reading.temperature?.let { "$it°" } ?: "–",
            style = TextStyle(color = WidgetColors.text, 
                fontSize = if (bold) 30.sp else 26.sp,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            ),
        )
        Text(
            text = reading.humidity?.let { "$it%" } ?: "–",
            style = TextStyle(color = WidgetColors.text, fontSize = 15.sp),
        )
    }
}

/** Full landscape layout: titled columns with comfort under indoor. */
@Composable
private fun RowMetricColumns(snapshot: WeatherSnapshot) {
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MetricColumn("Indoor", snapshot.indoor, GlanceModifier.defaultWeight(), bold = true)
        Spacer(GlanceModifier.width(4.dp))
        MetricColumn("Out 1", snapshot.outdoor1, GlanceModifier.defaultWeight())
        MetricColumn("Out 2", snapshot.outdoor2, GlanceModifier.defaultWeight())
        MetricColumn("Out 3", snapshot.outdoor3, GlanceModifier.defaultWeight())
    }
}

@Composable
private fun MetricColumn(title: String, reading: Reading, modifier: GlanceModifier, bold: Boolean = false) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(text = title, style = TextStyle(color = WidgetColors.text, fontSize = 12.sp, fontWeight = FontWeight.Medium))
        Text(
            text = reading.temperature?.let { "$it°" } ?: "–",
            style = TextStyle(color = WidgetColors.text, 
                fontSize = if (bold) 24.sp else 20.sp,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            ),
        )
        Text(
            text = reading.humidity?.let { "$it%" } ?: "–",
            style = TextStyle(color = WidgetColors.text, fontSize = 14.sp),
        )
        if (bold) {
            reading.value?.takeIf { it.isNotBlank() }?.let {
                Text(text = it, style = TextStyle(color = WidgetColors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium))
            }
        }
    }
}

/** Portrait layout: stacked rows, title + temp, humidity and comfort beneath. */
@Composable
private fun ColumnMetric(snapshot: WeatherSnapshot) {
    Column(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowMetricRow("Indoor", snapshot.indoor, bold = true)
        Spacer(GlanceModifier.height(8.dp))
        RowMetricRow("Out 1", snapshot.outdoor1)
        Spacer(GlanceModifier.height(4.dp))
        RowMetricRow("Out 2", snapshot.outdoor2)
        Spacer(GlanceModifier.height(4.dp))
        RowMetricRow("Out 3", snapshot.outdoor3)
    }
}

@Composable
private fun RowMetricRow(title: String, reading: Reading, bold: Boolean = false) {
    Column(
        modifier = GlanceModifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = title,
                style = TextStyle(color = WidgetColors.text, 
                    fontSize = if (bold) 17.sp else 15.sp,
                    fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
                ),
            )
            Spacer(GlanceModifier.defaultWeight())
            Text(
                text = reading.temperature?.let { "$it°" } ?: "–",
                style = TextStyle(color = WidgetColors.text, 
                    fontSize = if (bold) 34.sp else 27.sp,
                    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                ),
            )
        }
        Text(
            text = reading.humidity?.let { "$it%" } ?: "–",
            style = TextStyle(color = WidgetColors.text, fontSize = if (bold) 19.sp else 16.sp),
        )
        if (bold) {
            reading.value?.takeIf { it.isNotBlank() }?.let {
                Text(text = it, style = TextStyle(color = WidgetColors.text, fontSize = 15.sp, fontWeight = FontWeight.Medium))
            }
        }
    }
}
