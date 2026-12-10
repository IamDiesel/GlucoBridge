package de.glucobridge.app.quick

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.glucobridge.app.MainActivity
import de.glucobridge.app.ui.journal.EntryIcon
import de.glucobridge.domain.QuickLaunchAction

const val EXTRA_QUICK_ACTION = "de.glucobridge.app.extra.QUICK_ACTION"

fun parseQuickAction(intent: Intent?): QuickLaunchAction? {
    val raw = intent?.getStringExtra(EXTRA_QUICK_ACTION) ?: return null
    return runCatching { QuickLaunchAction.valueOf(raw) }.getOrNull()
}

fun resolveConfiguredQuickAction(context: Context): QuickLaunchAction {
    val prefs = context.applicationContext.getSharedPreferences("glucobridge_settings", Context.MODE_PRIVATE)
    val raw = prefs.getString("quick_trigger_action", null)
    return runCatching { if (raw != null) QuickLaunchAction.valueOf(raw) else QuickLaunchAction.PICKER }
        .getOrDefault(QuickLaunchAction.PICKER)
}

fun mainActionIntent(context: Context, action: QuickLaunchAction): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        .putExtra(EXTRA_QUICK_ACTION, action.name)

fun launchMainWithAction(context: Context, action: QuickLaunchAction) {
    context.startActivity(mainActionIntent(context, action))
}

fun applyQuickTapAliasEnabled(context: Context, enabled: Boolean) {
    val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    runCatching {
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, QuickEntryActivity::class.java),
            state,
            PackageManager.DONT_KILL_APP
        )
    }
}

fun isQuickTapAliasEnabled(context: Context): Boolean = runCatching {
    val state = context.packageManager.getComponentEnabledSetting(ComponentName(context, QuickEntryActivity::class.java))
    state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
}.getOrDefault(false)

fun isAssistantRoleAvailable(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        runCatching { context.getSystemService(RoleManager::class.java)?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true }
            .getOrDefault(false)

fun isAssistantRoleHeld(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        runCatching { context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true }
            .getOrDefault(false)

fun requestAssistantRoleIntent(context: Context): Intent? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching { context.getSystemService(RoleManager::class.java)?.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) }.getOrNull()
    } else null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickActionSheet(onSelect: (QuickLaunchAction) -> Unit, onDismiss: () -> Unit) {
    val actions = listOf(
        Triple(QuickLaunchAction.PHOTO, 0, "Teller oder Zutat direkt abfotografieren"),
        Triple(QuickLaunchAction.BARCODE, 2, "Verpacktes Produkt scannen"),
        Triple(QuickLaunchAction.FAVORITE, 3, "Aus Favoriten, Gerichten & Lebensmitteln wählen"),
        Triple(QuickLaunchAction.MEAL, 1, "Neue Mahlzeit im Tagebuch öffnen"),
        Triple(QuickLaunchAction.BOLUS, 4, "Korrektur- oder Einzelbolus eintragen"),
        Triple(QuickLaunchAction.BASAL, 5, "Basaldosis eintragen")
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Schnelleingabe", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            actions.forEachIndexed { idx, (action, iconKind, hint) ->
                if (idx > 0) HorizontalDivider()
                Surface(
                    onClick = { onSelect(action) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        EntryIcon(iconKind, 22.dp)
                        Column(Modifier.weight(1f)) {
                            Text(action.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Abbrechen") }
            Spacer(Modifier.height(16.dp))
        }
    }
}
