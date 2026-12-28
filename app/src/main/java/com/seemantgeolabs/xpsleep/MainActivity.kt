package com.seemantgeolabs.xpsleep

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.alarms.AlarmActivity
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.sensors.granted
import com.seemantgeolabs.xpsleep.tracking.Live
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import com.seemantgeolabs.xpsleep.ui.*
import kotlinx.coroutines.flow.update

class MainActivity : ComponentActivity() {
    private val model by viewModels<SleepModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) model.open(intent)
        setContent {
            val data by model.library.collectAsStateWithLifecycle()
            SleepTheme(data.prefs) { App(model, data) }
        }
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
        if (model.library.value.ready) model.work(job = { model.clock.reschedule(foreground = true) })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        model.open(intent)
    }
}

private data class Tab(val page: Page, val label: String, val icon: ImageVector)
private val tabs = listOf(
    Tab(Page.SLEEP, "Sleep", Icons.Rounded.Bedtime), Tab(Page.ALARMS, "Alarms", Icons.Rounded.Alarm),
    Tab(Page.SOUNDS, "Sounds", Icons.Rounded.GraphicEq), Tab(Page.JOURNAL, "Journal", Icons.AutoMirrored.Rounded.MenuBook),
    Tab(Page.TRENDS, "Trends", Icons.Rounded.Insights),
)

@Composable
private fun App(vm: SleepModel, data: Library) {
    val live by TrackingService.live.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.route) { snack.currentSnackbarData?.dismiss() }
    LaunchedEffect(vm) { vm.messages.collect { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(it) } }
    LaunchedEffect(live.finishedId, data.ready) {
        if (!data.ready) return@LaunchedEffect
        live.finishedId?.let { id ->
            vm.afterTracking(id)
            TrackingService.live.update { if (it.finishedId == id) it.copy(finishedId = null) else it }
        }
    }
    BackHandler(vm.nested || vm.route.page != Page.SLEEP) {
        if (vm.nested) vm.back() else vm.home()
    }
    ActivityRequests(vm)
    Shortcuts(vm, data)
    Surface(Modifier.fillMaxSize(), color = palette.surface) {
        if (!data.ready || vm.loadError) Loading(vm)
        else Column {
            RingingBanner(vm)
            Shell(vm, data, live, snack)
        }
    }
}

@Composable
private fun Shortcuts(vm: SleepModel, data: Library) {
    if (!data.ready) return
    LaunchedEffect(vm.shortcutStart) {
        val action = vm.shortcutStart ?: return@LaunchedEffect
        vm.shortcutStart = null
        if (vm.timerReview == null) vm.requestStart(shortcut = action)
    }
    val review = vm.timerReview ?: return
    val clock by vm.clock.state.collectAsStateWithLifecycle()
    val close = { vm.timerReview = null }
    when {
        review == TimerReview.GOAL && clock.alarms.any { it.kind == AlarmKind.GOAL } ->
            LaunchedEffect(review) { vm.home(Page.ALARMS) }
        data.active != null -> LaunchedEffect(review) {
            close()
            vm.show("Finish the current session before starting another.")
        }
        review == TimerReview.NAP -> NapDialog(vm, close = close)
        else -> GoalAlarmDialog(vm, clock, emptyList(), close)
    }
}

@Composable
private fun RingingBanner(vm: SleepModel) {
    val ringing by AlarmService.active.collectAsStateWithLifecycle()
    if (ringing == null) return
    fun openAlarm() {
        vm.context.startActivity(Intent(vm.context, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    LaunchedEffect(ringing) { openAlarm() }
    Box(Modifier.statusBarsPadding().padding(horizontal = Side)) {
        Banner("An alarm is ringing.", warn = true, action = "Open alarm", onClick = ::openAlarm)
    }
}

@Composable
private fun Loading(vm: SleepModel) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (!vm.loadError) CircularProgressIndicator()
        else Column(Modifier.padding(24.dp)) {
            Text("Couldn’t open your journal", style = face.headlineSmall)
            Gap()
            Hint("Check your phone’s storage and try again. Your data has been left in place.")
            Gap()
            Primary("Try again", Icons.Rounded.Refresh, onClick = vm::load)
        }
    }
}

@Composable
private fun ActivityRequests(vm: SleepModel) {
    val request = vm.startRequest
    val notify = vm.userAction
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        vm.requestingPermissions = false
        permissionNotice(result)?.let(vm::show)
        vm.startRequest?.let(vm::begin)
        vm.userAction?.invoke()
        vm.userAction = null
    }
    LaunchedEffect(request, notify) {
        if (vm.requestingPermissions || request == null && notify == null) return@LaunchedEffect
        val list = permissions(vm, request?.prefs)
        if (list.isNotEmpty()) {
            vm.requestingPermissions = true
            launcher.launch(list.toTypedArray())
        }
        else {
            request?.let(vm::begin)
            notify?.invoke()
            vm.userAction = null
        }
    }
}

/** Notification access takes priority because the owner might miss a wake-up. */
internal fun permissionNotice(grants: Map<String, Boolean>): String? = when {
    grants[Manifest.permission.POST_NOTIFICATIONS] == false -> "Notifications are off. Review Alarm check before bed."
    grants[Manifest.permission.RECORD_AUDIO] == false && grants[Manifest.permission.BLUETOOTH_CONNECT] == false ->
        "Microphone and Bluetooth access are off. Review Tracking setup."
    grants[Manifest.permission.RECORD_AUDIO] == false -> "Microphone access is off. Sonar and sound analysis are unavailable."
    grants[Manifest.permission.BLUETOOTH_CONNECT] == false -> "Nearby devices access is off. Bluetooth readings are unavailable."
    else -> null
}

private fun permissions(vm: SleepModel, prefs: Preferences?) = buildList {
    if (Build.VERSION.SDK_INT >= 33 && !vm.context.granted(Manifest.permission.POST_NOTIFICATIONS))
        add(Manifest.permission.POST_NOTIFICATIONS)
    if (prefs?.usesMic == true && !vm.context.granted(Manifest.permission.RECORD_AUDIO))
        add(Manifest.permission.RECORD_AUDIO)
    if (prefs?.usesBluetooth == true && Build.VERSION.SDK_INT >= 31 &&
        !vm.context.granted(Manifest.permission.BLUETOOTH_CONNECT)) add(Manifest.permission.BLUETOOTH_CONNECT)
}

@Composable
private fun Shell(vm: SleepModel, data: Library, live: Live, snack: SnackbarHostState) {
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() >= 600.dp }
    val page = vm.route.page
    val width = if (page in listOf(Page.SLEEP, Page.SOUNDS, Page.TRENDS)) 1050.dp else 730.dp
    val root = !vm.nested
    val state = rememberSaveableStateHolder()
    val nestedKeys = vm.nestedKeys
    val retained = remember { mutableSetOf<String>() }
    LaunchedEffect(nestedKeys) {
        (retained - nestedKeys.toSet()).forEach(state::removeState)
        retained.clear()
        retained.addAll(nestedKeys)
    }
    Scaffold(
        modifier = Modifier.imePadding(), containerColor = palette.surface,
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = { if (root && !wide) BottomBar(vm, page) },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (wide && root) Rail(vm, page)
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = width).fillMaxSize()) {
                    Header(vm, live.running != null)
                    if (vm.operation != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (root) state.SaveableStateProvider(page.name) { RootPage(vm, data, live) }
                    else state.SaveableStateProvider(vm.route.key) {
                        CompositionLocalProvider(LocalSearchTarget provides vm.route.target) { NestedPage(vm, data) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomBar(vm: SleepModel, page: Page) {
    NavigationBar(containerColor = palette.surfaceContainerLow, tonalElevation = 0.dp) {
        for (tab in tabs) NavigationBarItem(page == tab.page, { vm.home(tab.page) },
            icon = { Icon(tab.icon, null) }, label = { Text(tab.label, maxLines = 1, style = face.labelSmall) },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = palette.onPrimaryContainer, selectedTextColor = palette.primary,
                indicatorColor = palette.primaryContainer, unselectedIconColor = palette.onSurfaceVariant,
            ))
    }
}

@Composable
private fun Rail(vm: SleepModel, page: Page) {
    val compact = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 410.dp }
    NavigationRail(containerColor = palette.surfaceContainerLow, windowInsets = WindowInsets(0, 0, 0, 0)) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (tab in tabs) NavigationRailItem(page == tab.page, { vm.home(tab.page) },
                icon = { Icon(tab.icon, if (compact) tab.label else null) },
                label = if (compact) null else ({ Text(tab.label, style = face.labelSmall) }))
        }
    }
}

@Composable
private fun Header(vm: SleepModel, tracking: Boolean) {
    val route = vm.route
    val title = routeTitle(route, tracking)
    val density = LocalDensity.current
    val size = LocalWindowInfo.current.containerSize
    val short = with(density) { size.height.toDp() < 480.dp }
    val compact = with(density) { size.width.toDp() < 360.dp || fontScale > 1.35f }
    val style = when {
        vm.nested || compact -> face.headlineSmall
        short -> face.headlineMedium
        else -> face.headlineLarge
    }
    Row(Modifier.fillMaxWidth().heightIn(min = if (short) 56.dp else 72.dp)
        .padding(start = if (vm.nested) 6.dp else Side, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (vm.nested) PaddedIcon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = vm::back)
        Text(title, Modifier.weight(1f).semantics { heading() }, style = style,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        HeaderActions(vm, route)
    }
}

@Composable
private fun HeaderActions(vm: SleepModel, route: Route) {
    when (route.page) {
        Page.ALARMS -> PaddedIcon(Icons.Rounded.Tune, "Alarm defaults") { vm.go(Page.ALARM_DEFAULTS) }
        Page.JOURNAL -> PaddedIcon(Icons.Rounded.ImportExport, "Import or export") { vm.go(Page.DATA) }
        Page.TRENDS -> PaddedIcon(Icons.Rounded.Flight, "Travel plan") { vm.go(Page.TRAVEL) }
        else -> Unit
    }
    if (!vm.nested || route.page == Page.SETTINGS && route.target == null) {
        PaddedIcon(Icons.Rounded.Search, "Search XP-Sleep") { vm.go(Page.SEARCH) }
    }
    if (!vm.nested) PaddedIcon(Icons.Rounded.Settings, "Settings") { vm.go(Page.SETTINGS) }
}

private fun routeTitle(route: Route, tracking: Boolean) = when {
    route.page == Page.ALARM_EDIT -> if (route.id == null) "New alarm" else "Edit alarm"
    route.page == Page.EDIT -> if (route.id == null) "Add sleep" else "Edit entry"
    route.page == Page.SLEEP && tracking -> "Tracking"
    else -> route.page.title
}

@Composable
private fun RootPage(vm: SleepModel, data: Library, live: Live) {
    when (vm.route.page) {
        Page.SLEEP -> SleepScreen(vm, data, live)
        Page.ALARMS -> AlarmsScreen(vm)
        Page.SOUNDS -> SoundsScreen(vm)
        Page.JOURNAL -> JournalScreen(vm, data.history)
        Page.TRENDS -> TrendsScreen(vm, data.history)
        else -> Unit
    }
}

@Composable
private fun NestedPage(vm: SleepModel, data: Library) {
    when (vm.route.page) {
        Page.SEARCH -> SearchScreen(vm, data)
        Page.TRENDS -> TrendsScreen(vm, data.history)
        Page.RECORDINGS -> RecordingsScreen(vm, data)
        Page.TAGS -> ManageTags(vm, data)
        Page.SETTINGS -> SettingsScreen(vm)
        Page.SENSORS -> SensorsScreen(vm, data.active != null)
        Page.GOALS -> GoalsScreen(vm)
        Page.PERSONAL_GOAL -> PersonalGoalScreen(vm, data)
        Page.OVERLAPS -> OverlapReview(vm, data.history)
        Page.DATA -> DataScreen(vm, data)
        Page.HEALTH -> HealthScreen(vm)
        Page.ALARM_EDIT, Page.ALARM_DEFAULTS, Page.COPY_ALARM -> AlarmEditor(vm, vm.route.id)
        Page.DETAIL -> DetailScreen(vm, vm.route.id.orEmpty())
        Page.EDIT -> EntryEditor(vm, vm.route.id)
        Page.BREATH -> BreathingScreen()
        Page.TRAVEL -> TravelScreen()
        Page.ABOUT -> AboutScreen()
        else -> Unit
    }
}
