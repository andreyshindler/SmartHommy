package com.smarthommy.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.smarthommy.app.AppContainer
import com.smarthommy.app.SmartHommyApp
import com.smarthommy.app.data.HomeRepository
import com.smarthommy.app.data.model.Command
import com.smarthommy.app.data.network.LiveUpdates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@Composable
fun appContainer(): AppContainer = (LocalContext.current.applicationContext as SmartHommyApp).container

/** Builds a ViewModel that needs the AppContainer. */
@Composable
inline fun <reified VM : ViewModel> containerViewModel(key: String? = null, crossinline create: (AppContainer) -> VM): VM {
    val container = appContainer()
    return viewModel(
        key = key,
        factory = viewModelFactory { initializer { create(container) } },
    )
}

class HomeViewModel(private val home: HomeRepository, live: LiveUpdates) : ViewModel() {
    val state = home.state
    val messages = home.messages
    val live = live.status

    private val _refreshing = MutableStateFlow(false)
    val refreshing = _refreshing.asStateFlow()

    init {
        if (home.state.value.devices.isEmpty()) viewModelScope.launch { home.refresh() }
    }

    fun refresh() = viewModelScope.launch {
        _refreshing.value = true
        home.refresh()
        _refreshing.value = false
    }

    fun send(deviceId: String, command: Command) = viewModelScope.launch { home.send(deviceId, command) }
}
