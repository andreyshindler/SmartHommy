package com.smarthommy.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.smarthommy.app.data.network.LiveStatus
import com.smarthommy.app.data.session.SessionState
import com.smarthommy.app.push.Notifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class SmartHommyApp : Application() {
    lateinit var container: AppContainer
        private set

    private val foreground = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannel(this)
        container.firebase.startFromLastSettings()
        container.scope.launch { container.session.restore() }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground.value = true }
            override fun onStop(owner: LifecycleOwner) { foreground.value = false }
        })

        // Live updates only while the app is visible and signed in; clear data on sign-out.
        container.scope.launch {
            combine(foreground, container.session.state) { fg, s -> fg to s }.collect { (fg, s) ->
                when {
                    s is SessionState.LoggedIn && fg -> {
                        container.live.start(s.serverUrl)
                        // Keeps this phone registered and notices notifications turned on or off in the system settings.
                        launch { container.push.refresh() }
                        // Android drops geofences when location is switched off; put arrive & leave's back.
                        launch { container.geofence.rewatch() }
                    }
                    s is SessionState.LoggedOut -> {
                        container.live.stop()
                        container.home.clear()
                        container.integrations.clear()
                        container.automations.clear()
                        container.google.clear()
                        container.push.clear()
                        container.presence.clear()
                        container.tileSlots.clear()
                    }
                    s is SessionState.LoggedIn -> {
                        // Going to the background: keep the home as it is now for next time.
                        container.home.save(live = container.live.status.value == LiveStatus.Live)
                        container.live.stop()
                    }
                    else -> Unit
                }
            }
        }
    }
}
