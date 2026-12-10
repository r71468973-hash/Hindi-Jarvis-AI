package com.agentic91.hindijarvis

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.agentic91.hindijarvis.ui.JarvisRoot
import com.agentic91.hindijarvis.ui.theme.JarvisTheme
import com.agentic91.hindijarvis.viewmodel.JarvisViewModel

class MainActivity : ComponentActivity() {
    // Same instance as the one JarvisRoot uses (both are scoped to this activity).
    private val viewModel: JarvisViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            JarvisTheme {
                JarvisRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.setForeground(true)
    }

    override fun onPause() {
        viewModel.setForeground(false)
        super.onPause()
    }
}
