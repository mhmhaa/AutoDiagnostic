package com.example.autodiagnostic

import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.example.autodiagnostic.presentation.navigation.AppNavHost
import com.example.autodiagnostic.presentation.ui.theme.AutoDiagnosticTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        val app = application as AutoDiagnosticApplication
        setContent {
            AutoDiagnosticTheme {
                val account by app.accounts.session.collectAsStateWithLifecycle()
                var profileVisible by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(account?.token) {
                    app.accountData(account?.id).awaitRecordingRecovery()
                    val active = account ?: return@LaunchedEffect
                    val scope = app.accountData(active.id)
                    val sync = checkNotNull(scope.sync)
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while (true) {
                            app.accounts.synchronize(active, sync)
                            delay(6_000)
                        }
                    }
                }
                key(account?.id) {
                    val owner = remember {
                        object : ViewModelStoreOwner {
                            override val viewModelStore = ViewModelStore()
                        }
                    }
                    DisposableEffect(owner) {
                        onDispose { owner.viewModelStore.clear() }
                    }
                    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                        AppNavHost(restoreProfile = profileVisible, onProfileVisible = { profileVisible = it })
                    }
                }
            }
        }
    }
}
