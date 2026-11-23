package de.glucobridge.wear

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text

/** Alarm-Bildschirm der Uhr: sagt, WARUM die Uhr vibriert hat (Art, Wert, Grenze, Uhrzeit). */
class AlarmActivity : ComponentActivity() {

    private var info by mutableStateOf<WatchAlarm.Info?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        info = WatchAlarm.last(this)
        setContent {
            MaterialTheme {
                Column(
                    modifier = Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val a = info
                    if (a == null) {
                        Text("Kein aktiver Alarm", color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center)
                    } else {
                        Text(
                            text = a.title,
                            color = if (a.isLow) Color(0xFFEF5350) else Color(0xFFFFCA28),
                            fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(a.text, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
                        Text("Alarm um ${clock(a.at)}", color = Color(0xFFBDBDBD), fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = {
                        WatchAlarm.dismissNotification(this@AlarmActivity)
                        finish()
                    }) { Text("OK") }
                }
            }
        }
    }

    /** Neuer Alarm, waehrend der Bildschirm schon offen ist. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        info = WatchAlarm.last(this)
    }

    private fun clock(ts: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts))
}
