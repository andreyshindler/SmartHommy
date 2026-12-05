package com.smarthommy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.takahirom.roborazzi.captureRoboImage
import com.smarthommy.app.data.AutomationsState
import com.smarthommy.app.data.GoogleState
import com.smarthommy.app.data.PushState
import com.smarthommy.app.data.model.PushDevice
import com.smarthommy.app.data.model.PushStatus
import com.smarthommy.app.ui.notifications.NotificationsScreen
import com.smarthommy.app.ui.presence.PresenceScreen
import com.smarthommy.app.ui.quick.QuickControlsScreen
import com.smarthommy.app.quick.TileTarget
import com.smarthommy.app.data.PresenceState
import com.smarthommy.app.data.model.PresenceStatus
import com.smarthommy.app.data.HomeState
import com.smarthommy.app.data.IntegrationsState
import com.smarthommy.app.data.TestData
import com.smarthommy.app.data.model.AppJson
import com.smarthommy.app.data.model.AutomationsResponse
import com.smarthommy.app.data.model.AvailableIntegration
import com.smarthommy.app.data.model.GoogleStatus
import com.smarthommy.app.data.model.HomeSettings
import com.smarthommy.app.data.model.ScenesResponse
import com.smarthommy.app.data.model.Device
import com.smarthommy.app.data.model.IntegrationHealth
import com.smarthommy.app.data.model.IntegrationInfo
import com.smarthommy.app.data.model.Room
import com.smarthommy.app.data.network.LiveStatus
import com.smarthommy.app.ui.automations.AutomationDraft
import com.smarthommy.app.ui.automations.AutomationEditorScreen
import com.smarthommy.app.ui.automations.AutomationsScreen
import com.smarthommy.app.ui.automations.AutomationsTab
import com.smarthommy.app.ui.automations.EditorUi
import com.smarthommy.app.ui.automations.SceneDraft
import com.smarthommy.app.ui.automations.SceneEditorScreen
import com.smarthommy.app.ui.device.DeviceScreen
import com.smarthommy.app.ui.google.GoogleScreen
import com.smarthommy.app.ui.rooms.RoomDraft
import com.smarthommy.app.ui.rooms.RoomEditorScreen
import com.smarthommy.app.ui.rooms.RoomsScreen
import com.smarthommy.app.ui.home.HomeScreen
import com.smarthommy.app.ui.integrations.ConnectScreen
import com.smarthommy.app.ui.integrations.ConnectUiState
import com.smarthommy.app.ui.integrations.IntegrationsScreen
import com.smarthommy.app.ui.integrations.initialValues
import com.smarthommy.app.ui.integrations.parseConfigSchema
import com.smarthommy.app.ui.login.LoginScreen
import com.smarthommy.app.ui.login.LoginUiState
import com.smarthommy.app.ui.settings.SettingsScreen
import com.smarthommy.app.ui.theme.Palette
import com.smarthommy.app.ui.theme.SmartHommyTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Renders each screen with sample data. Plain `testDebugUnitTest` only checks they compose;
 * `recordRoborazziDebug` also saves the images to docs/screenshots (paths are relative to android/app).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class ScreenshotTest {
    private fun device(json: String) = AppJson.decodeFromString<Device>(json)

    private val rooms = listOf(Room("r1", "Bedroom"), Room("r2", "Living room"), Room("r3", "Kitchen"))

    private val devices = listOf(
        device(TestData.LAMP_JSON).copy(name = "Floor lamp", roomId = "r2"),
        device(TestData.HEATER_JSON),
        device(TestData.BLIND_JSON).copy(name = "Living room blinds", roomId = "r2"),
        device(TestData.LAMP_JSON).copy(id = "d4", name = "Ceiling light", roomId = "r3", capabilities = device(TestData.LAMP_JSON).capabilities.map {
            if (it is com.smarthommy.app.data.model.OnOff) it.copy(state = com.smarthommy.app.data.model.OnOff.State(false)) else it
        }),
        device(TestData.LAMP_JSON).copy(id = "d5", name = "Hall plug", kind = "plug", online = false, capabilities = device(TestData.LAMP_JSON).capabilities.take(1)),
    )

    private val tuyaSchema = AppJson.parseToJsonElement(
        """{"type":"object","required":["accessId","accessSecret","region"],"properties":{
          "accessId":{"type":"string","title":"Access ID / Client ID"},
          "accessSecret":{"type":"string","title":"Access Secret / Client Secret","format":"password"},
          "region":{"type":"string","title":"Data center","enum":["cn","us","eu","in"],"default":"eu"},
          "realtime":{"type":"boolean","title":"Instant updates (needs Message Service enabled in the Tuya project)","default":true},
          "pollIntervalSeconds":{"type":"integer","title":"Refresh interval when instant updates are off or unavailable (seconds)","minimum":10,"maximum":3600,"default":60}}}""",
    ).jsonObject

    private fun capture(name: String, content: @Composable () -> Unit) = captureRoboImage("../../docs/screenshots/$name.png") {
        SmartHommyTheme {
            Box(Modifier.fillMaxSize().background(Palette.Ground)) { content() }
        }
    }

    @Test
    fun login() = capture("login") {
        LoginScreen(LoginUiState(server = "https://home.example.com", username = "me"), {}, {}, {}, {})
    }

    @Test
    fun home() = capture("home") {
        HomeScreen(
            state = HomeState(loading = false, rooms = rooms, devices = devices),
            live = LiveStatus.Live,
            refreshing = false,
            onRefresh = {}, onToggle = {}, onOpenDevice = {}, onAddIntegration = {},
            now = LocalDateTime.of(2026, 12, 4, 19, 30),
        )
    }

    @Test
    fun homeOffline() = capture("home-offline") {
        HomeScreen(
            state = HomeState(
                loading = false, rooms = rooms, devices = devices, error = "Can't reach the server", fromCache = true,
                asOf = LocalDateTime.of(2026, 12, 4, 18, 52).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
            ),
            live = LiveStatus.Offline,
            refreshing = false,
            onRefresh = {}, onToggle = {}, onOpenDevice = {}, onAddIntegration = {},
            now = LocalDateTime.of(2026, 12, 4, 19, 30),
        )
    }

    @Test
    fun homeEmpty() = capture("home-empty") {
        HomeScreen(HomeState(loading = false), LiveStatus.Connecting, false, {}, {}, {}, {}, LocalDateTime.of(2026, 12, 4, 9, 0))
    }

    @Test
    fun light() = capture("device-light") {
        DeviceScreen(devices[0].copy(capabilities = devices[0].capabilities + AppJson.decodeFromString<Device>(
            """{"id":"x","integrationId":"t","externalId":"x","name":"x","kind":"light","online":true,"capabilities":[
              {"type":"ColorTemperature","state":{"kelvin":3000},"range":{"min":2700,"max":6500}}]}""",
        ).capabilities), rooms, {}, {}, {}, {}, {}, {})
    }

    @Test
    fun thermostat() = capture("device-thermostat") {
        DeviceScreen(devices[1], rooms, {}, {}, {}, {}, {}, {})
    }

    @Test
    fun blinds() = capture("device-blinds") {
        DeviceScreen(devices[2], rooms, {}, {}, {}, {}, {}, {})
    }

    private val speaker = device(TestData.SPEAKER_JSON)

    @Test
    fun speaker() = capture("device-speaker") {
        DeviceScreen(
            speaker.copy(roomId = "r3"), rooms, {}, {}, {}, {}, {}, {},
            announce = com.smarthommy.app.ui.device.AnnounceState(sent = "Dinner's ready"),
        )
    }

    /** Taller than the others, so the Announce step below the trigger shows. */
    @Test
    @Config(sdk = [36], qualifiers = "w390dp-h1500dp-xxhdpi")
    fun announceStep() = capture("automation-announce") {
        AutomationEditorScreen(
            ui = EditorUi(
                AutomationDraft(
                    "Dinner time",
                    trigger = com.smarthommy.app.data.model.Trigger.Time("18:30", listOf(1, 2, 3, 4, 5)),
                    actions = listOf(
                        com.smarthommy.app.data.model.Action.Announce(listOf("d8"), "Dinner's ready, come to the kitchen", 60),
                        com.smarthommy.app.data.model.Action.Device("d8", com.smarthommy.app.ui.automations.command("Volume", "level" to 25)),
                    ),
                ),
                isNew = true,
            ),
            devices = automationDevices + speaker, scenes = scenes, settings = automationsState.settings, runs = emptyList(), running = false,
            onEdit = {}, onSave = {}, onDelete = {}, onRun = {}, onBack = {}, now = now, zone = london,
        )
    }

    @Test
    fun integrations() = capture("integrations") {
        val tuya = IntegrationInfo(
            id = "tuya", displayName = "Tuya Cloud", status = "connected", deviceCount = 14,
            lastSyncAt = Instant.now().minusSeconds(240).toString(),
            health = IntegrationHealth(ok = true, details = AppJson.parseToJsonElement("""{"realtime":"connected"}""") as JsonObject),
        )
        IntegrationsScreen(
            state = IntegrationsState(
                loading = false,
                connected = listOf(tuya),
                available = listOf(
                    AvailableIntegration("tuya", "Tuya Cloud", "Tuya / Smart Life devices", tuyaSchema),
                    AvailableIntegration("demo", "Demo devices", "Pretend devices to try SmartHommy without hardware", JsonObject(emptyMap())),
                ),
            ),
            refreshing = false, onRefresh = {}, onConnect = {}, onSync = {}, onDisconnect = {},
        )
    }

    @Test
    fun connect() = capture("connect-tuya") {
        val fields = parseConfigSchema(tuyaSchema)
        ConnectScreen(
            ConnectUiState(
                title = "Tuya Cloud",
                description = "Tuya / Smart Life devices through a Tuya IoT Platform cloud project.",
                fields = fields,
                values = initialValues(fields, null) + ("accessId" to "p4x9w2mk7d"),
                errors = mapOf("accessSecret" to "Required"),
            ),
            {}, { _, _ -> }, {},
        )
    }

    @Test
    fun settings() = capture("settings") {
        SettingsScreen(
            "https://home.example.com", "me", LiveStatus.Live, "0.1.0",
            home = AppJson.decodeFromString<HomeSettings>(TestData.SETTINGS_JSON),
            google = GoogleState(loading = false, status = googleLinked),
            rooms = 3,
            push = PushState(loading = false, allowed = true, thisPhoneId = "p1", status = pushStatus),
            presence = presenceState,
            onOpenGoogle = {}, onOpenRooms = {}, onOpenNotifications = {}, onOpenPresence = {}, quickTiles = 2, onOpenQuick = {}, onTimeZone = {}, onLocation = { _, _ -> }, onSignOut = {},
        )
    }

    private val automationDevices = devices + device(TestData.SENSOR_JSON)
    private val automations = AppJson.decodeFromString<AutomationsResponse>(TestData.AUTOMATIONS_JSON).automations
    private val scenes = AppJson.decodeFromString<ScenesResponse>(TestData.SCENES_JSON).scenes
    private val automationsState = AutomationsState(
        loading = false, loaded = true, automations = automations, scenes = scenes,
        settings = AppJson.decodeFromString<HomeSettings>(TestData.SETTINGS_JSON),
    )
    private val now = Instant.parse("2026-12-04T12:00:00Z")
    private val london = ZoneId.of("Europe/London")

    @Test
    fun automations() = capture("automations") {
        AutomationsScreen(
            automationsState, automationDevices, AutomationsTab.Automations, {}, false, {}, {}, { _, _ -> }, {}, {},
            now = now, zone = london,
        )
    }

    @Test
    fun scenes() = capture("scenes") {
        AutomationsScreen(
            automationsState.copy(running = setOf("s2")), automationDevices, AutomationsTab.Scenes, {}, false, {}, {}, { _, _ -> }, {}, {},
            now = now, zone = london,
        )
    }

    @Test
    fun automationEditor() = capture("automation-editor") {
        val a = automations[1]
        AutomationEditorScreen(
            ui = EditorUi(AutomationDraft(a.name, a.enabled, a.trigger, a.conditions, a.actions + com.smarthommy.app.data.model.Action.Notify("Someone's in the hall")), isNew = false),
            devices = automationDevices, scenes = scenes, settings = automationsState.settings, runs = emptyList(), running = false,
            onEdit = {}, onSave = {}, onDelete = {}, onRun = {}, onBack = {}, now = now, zone = london,
        )
    }

    @Test
    fun sceneEditor() = capture("scene-editor") {
        val s = scenes[1]
        SceneEditorScreen(
            EditorUi(SceneDraft(s.name, s.icon ?: "sparkle", s.actions), isNew = false),
            automationDevices, onEdit = {}, onSave = {}, onDelete = {}, onRun = {}, onBack = {},
        )
    }

    private val googleLinked = AppJson.decodeFromString<GoogleStatus>(TestData.GOOGLE_JSON)

    @Test
    fun google() = capture("google") {
        GoogleScreen(
            GoogleState(loading = false, status = googleLinked), automationDevices + device(TestData.CAMERA_JSON), rooms, scenes,
            now = now, zone = london,
            onBack = {}, onRetry = {}, onCopy = { _, _ -> }, onDeviceVisible = { _, _ -> }, onSceneVisible = { _, _ -> }, onSync = {}, onUnlink = {},
        )
    }

    @Test
    fun googleSetup() = capture("google-setup") {
        GoogleScreen(
            GoogleState(loading = false, status = GoogleStatus(
                configured = false,
                fulfillmentUrl = "https://home.example.com/google/fulfillment",
                authorizeUrl = "https://home.example.com/oauth/authorize",
                tokenUrl = "https://home.example.com/oauth/token",
            )),
            automationDevices, rooms, scenes, now = now, zone = london,
            onBack = {}, onRetry = {}, onCopy = { _, _ -> }, onDeviceVisible = { _, _ -> }, onSceneVisible = { _, _ -> }, onSync = {}, onUnlink = {},
        )
    }

    private val iconRooms = listOf(Room("r1", "Bedroom", "bed"), Room("r2", "Living room", "sofa"), Room("r3", "Kitchen", "kitchen"))

    @Test
    fun rooms() = capture("rooms") {
        RoomsScreen(HomeState(loading = false, rooms = iconRooms, devices = automationDevices), {}, {}, { _, _ -> })
    }

    @Test
    fun roomEditor() = capture("room-editor") {
        RoomEditorScreen(
            EditorUi(RoomDraft("Living room", "sofa", setOf("d1", "d3", "d6")), isNew = false),
            "r2", automationDevices, iconRooms, {}, {}, {}, {},
        )
    }

    private val pushStatus = AppJson.decodeFromString<PushStatus>(TestData.PUSH_JSON).let {
        it.copy(devices = listOf(PushDevice("p1", "Pixel 9", "2026-12-01T10:00:00Z", "2026-12-04T11:58:00Z")) + it.devices)
    }

    @Test
    fun notifications() = capture("notifications") {
        NotificationsScreen(
            PushState(loading = false, allowed = true, thisPhoneId = "p1", status = pushStatus),
            canAsk = false, now = now, zone = london, onBack = {}, onAllow = {}, onTest = {}, onRemove = {},
        )
    }

    private val presenceState = PresenceState(
        loading = false, enabled = true, hasLocation = true, hasBackgroundLocation = true, phoneId = "p-me",
        status = AppJson.decodeFromString<PresenceStatus>(TestData.PRESENCE_JSON),
    )

    @Test
    fun presence() = capture("presence") {
        PresenceScreen(
            presenceState, homeSet = true, settingsLoaded = true, now = now, zone = london,
            onBack = {}, onToggle = {}, onAllowAllTheTime = {}, onRemove = {},
        )
    }

    @Test
    fun presenceNeedsPermission() = capture("presence-permission") {
        PresenceScreen(
            presenceState.copy(hasBackgroundLocation = false), homeSet = true, settingsLoaded = true, now = now, zone = london,
            onBack = {}, onToggle = {}, onAllowAllTheTime = {}, onRemove = {},
        )
    }

    @Test
    fun quickControls() = capture("quick-controls") {
        QuickControlsScreen(
            slots = listOf(TileTarget.Device("d1", "Desk lamp"), TileTarget.Scene("s2", "Movie night"), null),
            devices = devices, scenes = scenes, canAddTile = true, canPinWidget = true,
            onBack = {}, onSet = { _, _ -> }, onAddTile = {}, onPinWidget = {},
        )
    }
}
