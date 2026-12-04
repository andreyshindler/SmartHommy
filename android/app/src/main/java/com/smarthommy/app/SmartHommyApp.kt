package com.smarthommy.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.smarthommy.app.data.session.SessionState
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
        container.scope.launch { container.session.restore() }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground.value = true }
            override fun onStop(owner: LifecycleOwner) { foreground.value = false }
        })

        // Live updates only while the app is visible and signed in; clear data on sign-out.
        container.scope.launch {
            combine(foreground, container.session.state) { fg, s -> fg to s }.collect { (fg, s) ->
                when {
                    s is SessionState.LoggedIn && fg -> container.live.start(s.serverUrl)
                    s is SessionState.LoggedOut -> {
                        container.live.stop()
                        container.home.clear()
                        container.integrations.clear()
                        container.automations.clear()
                        container.google.clear()
                    }
                    else -> if (s !is SessionState.Loading) container.live.stop()
                }
            }
        }
    }
}
