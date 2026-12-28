package com.pureextract.studio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pureextract.studio.ui.StudioScreen
import com.pureextract.studio.ui.theme.PureExtractTheme
import android.content.Intent
import android.net.Uri
import com.pureextract.studio.viewmodel.StudioViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: StudioViewModel = viewModel()
            val state by vm.ui.collectAsState()
            PureExtractTheme(darkTheme = state.darkTheme) {
                StudioScreen(state = state, vm = vm)
            }
        }
    }
}
