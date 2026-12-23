package io.github.leaenojqdo.kiwacapture.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.leaenojqdo.kiwacapture.BuildConfig
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.data.repository.AppSettings
import io.github.leaenojqdo.kiwacapture.domain.model.LogSeverity
import io.github.leaenojqdo.kiwacapture.service.BatteryOptimizationHelper
import io.github.leaenojqdo.kiwacapture.security.AccountPlatform
import io.github.leaenojqdo.kiwacapture.ui.KiwaUiState
import io.github.leaenojqdo.kiwacapture.ui.components.GlassPanel
import io.github.leaenojqdo.kiwacapture.ui.components.StatusPill
import io.github.leaenojqdo.kiwacapture.ui.components.formatTimeOnly
import io.github.leaenojqdo.kiwacapture.ui.theme.JetBrainsMonoFamily
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette

@Composable
fun ActivityScreen(
    uiState: KiwaUiState,
    onClearLogs: () -> Unit,
    onExportLogs: (Uri) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalAeroPalette.current
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> if (uri != null) onExportLogs(uri) }
    var filter by remember { mutableStateOf<LogSeverity?>(null) }

    val logs = remember(uiState.coordinator.activeLogs, filter) {
        val base = uiState.coordinator.activeLogs.asReversed()
        if (filter == null) base else base.filter { it.severity == filter }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.nav_activity),
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { exportLauncher.launch("KiwaCapture-diagnostico.txt") },
                        modifier = Modifier.testTag("export_logs_button")
                    ) { Text("Exportar") }
                    IconButton(
                        onClick = onClearLogs,
                        modifier = Modifier.testTag("clear_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = stringResource(R.string.action_clear),
                            tint = palette.textPrimary
                        )
                    }
                }
            }
            Text(
                text = "Registros persistentes (últimos 300 eventos). Cookies, claves y tokens se redactan automáticamente. Exporta el archivo para compartirlo al diagnosticar errores.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = filter == null,
                    onClick = { filter = null },
                    label = { Text("Todos") }
                )
                FilterChip(
                    selected = filter == LogSeverity.INFO,
                    onClick = { filter = LogSeverity.INFO },
                    label = { Text("Info") }
                )
                FilterChip(
                    selected = filter == LogSeverity.WARNING,
                    onClick = { filter = LogSeverity.WARNING },
                    label = { Text("Avisos") }
                )
                FilterChip(
                    selected = filter == LogSeverity.ERROR,
                    onClick = { filter = LogSeverity.ERROR },
                    label = { Text("Errores") }
                )
            }
        }

        if (logs.isEmpty()) {
            item {
                GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 20.dp) {
                    Text(
                        text = "No hay eventos registrados para este filtro.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }
        } else {
            items(logs, key = { it.id }) { item ->
                val accent = when (item.severity) {
                    LogSeverity.ERROR -> palette.accentCoral
                    LogSeverity.WARNING -> palette.accentAmber
                    LogSeverity.INFO -> palette.accentAqua
                }
                GlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 14.dp,
                    contentPadding = 12.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(label = item.severity.name, accent = accent, showDot = false)
                        Text(
                            text = formatTimeOnly(item.timestampMillis),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = item.message,
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                        color = palette.textPrimary
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.http_403_note),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
        }
    }
}

@Composable
fun SettingsScreen(
    uiState: KiwaUiState,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onSaveSafFolder: (Uri, String) -> Unit,
    onResetFolder: () -> Unit,
    onSaveSecrets: (String, String, String) -> Unit,
    onClearSecrets: () -> Unit,
    onRefreshBattery: () -> Unit,
    onOpenAccount: (AccountPlatform) -> Unit,
    onDeleteAccount: (AccountPlatform) -> Unit,
    selectiveDeleteSupported: Boolean,
    cookieInfoSupported: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalAeroPalette.current
    val context = LocalContext.current
    val s = uiState.settings

    var intervalText by remember(s.intervalMinutes) { mutableStateOf(s.intervalMinutes.toString()) }
    var resText by remember(s.resolution) { mutableStateOf(s.resolution.toString()) }
    var fpsText by remember(s.framerate) { mutableStateOf(s.framerate.toString()) }
    var maxDurText by remember(s.defaultMaxDurationMinutes) { mutableStateOf(s.defaultMaxDurationMinutes.toString()) }
    var cbDomainText by remember(s.chaturbateDomain) { mutableStateOf(s.chaturbateDomain) }
    var cbUserAgentText by remember(s.userAgent) { mutableStateOf(s.userAgent) }
    var scDomainText by remember(s.stripchatDomain) { mutableStateOf(s.stripchatDomain) }
    var scUserAgentText by remember(s.stripchatUserAgent) { mutableStateOf(s.stripchatUserAgent) }

    var cbCookiesInput by remember { mutableStateOf("") }
    var scCookiesInput by remember { mutableStateOf("") }
    var pdKeyInput by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<AccountPlatform?>(null) }

    var notifGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }
            val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            val label = docId?.substringAfter(':')?.takeIf { it.isNotBlank() } ?: treeUri.lastPathSegment ?: "Carpeta SAF"
            onSaveSafFolder(treeUri, label)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.nav_settings),
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary
            )
        }

        item {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Text("Cuentas y sesiones", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "El navegador usa el perfil WebView persistente compartido. El estado de autenticación no se verifica automáticamente.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                if (!cookieInfoSupported) {
                    Text(
                        "Este WebView no expone atributos de cookies a la app; las capturas usarán solo la configuración legacy de Go.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
                Spacer(Modifier.height(8.dp))
                AccountPlatform.entries.forEach { platform ->
                    GlassPanel(modifier = Modifier.fillMaxWidth()) {
                        Text(platform.label, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
                        Text(
                            "Estado: desconocido (no verificado)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onOpenAccount(platform) },
                                modifier = Modifier.testTag("account_open_${platform.site}")
                            ) {
                                Text("Iniciar sesión / abrir")
                            }
                            OutlinedButton(
                                onClick = { confirmDelete = platform },
                                enabled = selectiveDeleteSupported,
                                modifier = Modifier.testTag("account_delete_${platform.site}")
                            ) {
                                Text("Eliminar datos")
                            }
                        }
                        if (!selectiveDeleteSupported) {
                            Text(
                                "El WebView instalado no confirma soporte para borrado por sitio. No se realizará ningún borrado.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        // Storage & SAF
        item {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = palette.accentAqua)
                    Text("Almacenamiento y exportación", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (s.customSafTreeUri.isBlank()) {
                        stringResource(R.string.storage_default_label)
                    } else {
                        "SAF persistente: ${s.customSafTreeLabel}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { safLauncher.launch(null) },
                        modifier = Modifier.testTag("pick_saf_folder_button")
                    ) {
                        Text("Elegir carpeta SAF")
                    }
                    if (s.customSafTreeUri.isNotBlank()) {
                        OutlinedButton(onClick = onResetFolder) {
                            Text("Usar defecto")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auto-exportar completados", style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
                    Switch(
                        checked = s.autoExportCompleted,
                        onCheckedChange = { checked -> onUpdateSettings { it.copy(autoExportCompleted = checked) } }
                    )
                }
            }
        }

        // Engine defaults
        item {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Text("Valores predeterminados del motor", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = resText,
                        onValueChange = { resText = it },
                        label = { Text("Resolución (p)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = fpsText,
                        onValueChange = { fpsText = it },
                        label = { Text("FPS") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxDurText,
                        onValueChange = { maxDurText = it },
                        label = { Text("Segmento (min)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = { intervalText = it },
                        label = { Text("Intervalo (min)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.profile_chaturbate_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.accentSky
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = cbDomainText,
                    onValueChange = { cbDomainText = it },
                    label = { Text("Dominio Chaturbate") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("chaturbate_domain_input")
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = cbUserAgentText,
                    onValueChange = { cbUserAgentText = it },
                    label = { Text("User-Agent Chaturbate (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("chaturbate_ua_input")
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.profile_stripchat_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.accentAmber
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = scDomainText,
                    onValueChange = { scDomainText = it },
                    label = { Text("Dominio Stripchat") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("stripchat_domain_input")
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = scUserAgentText,
                    onValueChange = { scUserAgentText = it },
                    label = { Text("User-Agent Stripchat (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("stripchat_ua_input")
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Tema Glass oscuro (Frutiger Aero)", style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
                    Switch(
                        checked = s.darkGlassTheme,
                        onCheckedChange = { checked -> onUpdateSettings { it.copy(darkGlassTheme = checked) } }
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        onUpdateSettings {
                            it.copy(
                                resolution = (resText.toIntOrNull() ?: 720).coerceAtLeast(240),
                                framerate = (fpsText.toIntOrNull() ?: 30).coerceIn(1, 120),
                                defaultMaxDurationMinutes = (maxDurText.toIntOrNull() ?: 20).coerceAtLeast(0),
                                intervalMinutes = (intervalText.toIntOrNull() ?: 1).coerceAtLeast(1),
                                chaturbateDomain = cbDomainText.trim().ifBlank { "https://chaturbate.com/" },
                                userAgent = cbUserAgentText.trim(),
                                stripchatDomain = scDomainText.trim().ifBlank { "https://stripchat.com/" },
                                stripchatUserAgent = scUserAgentText.trim()
                            )
                        }
                    },
                    modifier = Modifier.testTag("save_engine_defaults_button")
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
        }

        // Encrypted credentials via Android Keystore (isolated per service)
        item {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = palette.accentMint)
                    Text("Credenciales cifradas (Android Keystore)", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.profile_isolation_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Chaturbate: ${if (uiState.secretsStatus.hasChaturbateCookies) "Configurado" else "No configurado"} · " +
                        "Stripchat: ${if (uiState.secretsStatus.hasStripchatCookies) "Configurado" else "No configurado"} · " +
                        "PD Key: ${if (uiState.secretsStatus.hasStripchatPdKey) "Configurado" else "No configurado"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accentMint
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = cbCookiesInput,
                    onValueChange = { cbCookiesInput = it },
                    label = { Text("Cookies Chaturbate (dejar vacío para conservar)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("chaturbate_cookies_input")
                )
                Text(
                    "Pega la cabecera Cookie de Stripchat (solo pares nombre=valor). Se aplicará únicamente al dominio stripchat.com en el WebView de recuperación.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = scCookiesInput,
                    onValueChange = { scCookiesInput = it },
                    label = { Text("Cookies Stripchat (nombre=valor; ...)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("stripchat_cookies_input")
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pdKeyInput,
                    onValueChange = { pdKeyInput = it },
                    label = { Text("Stripchat PD Key (opcional, dejar vacío para conservar)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("stripchat_pd_key_input")
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onSaveSecrets(cbCookiesInput, scCookiesInput, pdKeyInput)
                            cbCookiesInput = ""
                            scCookiesInput = ""
                            pdKeyInput = ""
                        },
                        modifier = Modifier.testTag("save_secrets_button")
                    ) {
                        Text("Guardar cifrado")
                    }
                    OutlinedButton(onClick = onClearSecrets) {
                        Text(stringResource(R.string.action_clear))
                    }
                }
            }
        }

        // Notifications & Battery
        item {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.NotificationsActive, contentDescription = null, tint = palette.accentSky)
                    Text("Notificaciones y batería", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (notifGranted) "Permiso concedido" else "Permiso pendiente (Android 13+)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    if (!notifGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                            Text("Permitir")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.BatteryChargingFull, contentDescription = null, tint = palette.accentAmber)
                    Text(
                        text = stringResource(
                            if (uiState.batteryUnrestricted) R.string.battery_unrestricted else R.string.battery_optimized
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (uiState.batteryUnrestricted) palette.accentMint else palette.accentAmber
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.battery_explanation),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(BatteryOptimizationHelper.createRequestExemptionIntent(context))
                            }
                        },
                        modifier = Modifier.testTag("battery_settings_button")
                    ) {
                        Text("Abrir ajustes de batería")
                    }
                    OutlinedButton(onClick = onRefreshBattery) {
                        Text("Comprobar")
                    }
                }
            }
        }

        // Privacy & version
        item {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Text("Privacidad y versión", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.privacy_notice),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "KiwaCapture v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · " +
                        "AAR incluido: ${if (BuildConfig.ENGINE_AAR_BUNDLED) "Sí" else "No"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accentAqua
                )
            }
        }
    }

    confirmDelete?.let { platform ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Eliminar datos de ${platform.label}?") },
            text = {
                Text(
                    "Se solicitará el borrado de datos WebView atribuibles al sitio. Otros dominios auxiliares compartidos pueden conservar datos. Las cookies legacy importadas en Ajustes se conservarán."
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmDelete = null
                    onDeleteAccount(platform)
                }) { Text("Eliminar") }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmDelete = null }) { Text("Cancelar") }
            }
        )
    }
}
