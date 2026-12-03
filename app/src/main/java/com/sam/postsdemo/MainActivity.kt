package com.sam.postsdemo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import com.sam.postsdemo.di.ServiceLocator
import com.sam.postsdemo.ui.posts.PostsScreen
import com.sam.postsdemo.ui.theme.PostsDemoTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // GTP-27971: start in demo mode with `--ez demo true` (debug only). The "Demo mode" switch on screen flips it later.
        if (ServiceLocator.isDemoAvailable && intent.getBooleanExtra("demo", false)) {
            ServiceLocator.demoMode.isEnabled = true
        }
        setContent {
            PostsDemoTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    PostsScreen(
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}