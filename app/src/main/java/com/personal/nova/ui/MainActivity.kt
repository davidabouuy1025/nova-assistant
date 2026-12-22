package com.personal.nova.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.personal.nova.NovaApp
import com.personal.nova.R
import com.personal.nova.voice.AssistantService

class MainActivity : ComponentActivity() {
    private var tab by mutableIntStateOf(TALK)

    /** Goes up each time the user returns, so permission states are read again. */
    private var visit by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        tab = intent.getIntExtra(TAB, savedInstanceState?.getInt(TAB) ?: TALK)
        val app = application as NovaApp
        setContent {
            NovaTheme {
                Scaffold(bottomBar = {
                    NavigationBar {
                        listOf("Talk" to R.drawable.ic_home, "Access" to R.drawable.ic_access, "Options" to R.drawable.ic_tune).forEachIndexed { i, (name, icon) ->
                            NavigationBarItem(tab == i, { tab = i }, { Icon(painterResource(icon), null) }, label = { Text(name) })
                        }
                    }
                }) { inside ->
                    val modifier = Modifier.padding(inside)
                    when (tab) {
                        ACCESS -> AccessScreen(app.store, visit, modifier) { visit++ }
                        OPTIONS -> OptionsScreen(app.store, app.assistant.claude, modifier)
                        else -> TalkScreen(app, visit, modifier) { tab = ACCESS }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra(TAB)) tab = intent.getIntExtra(TAB, TALK)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(TAB, tab)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        visit++
        AssistantService.startIfWanted(this)
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    companion object {
        const val TAB = "tab"
        const val TALK = 0
        const val ACCESS = 1
        const val OPTIONS = 2

        /** Android lets an app open others freely while it is on screen itself. */
        @Volatile var visible = false
            private set
    }
}

@Composable
private fun NovaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFFFFC45C), onPrimary = Color(0xFF3A2700))
        else -> lightColorScheme(primary = Color(0xFF7A5200), onPrimary = Color.White)
    }
    MaterialTheme(colorScheme = colors, content = content)
}
