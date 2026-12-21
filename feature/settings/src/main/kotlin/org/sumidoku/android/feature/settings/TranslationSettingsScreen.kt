package org.sumidoku.android.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import java.util.UUID
import kotlinx.coroutines.delay
import org.sumidoku.android.core.network.translation.ModelThinkingCapability
import org.sumidoku.android.core.network.translation.ProviderFormat
import org.sumidoku.android.core.network.translation.ThinkingCapability
import org.sumidoku.android.core.network.translation.ThinkingCapabilityRegistry
import org.sumidoku.android.core.network.translation.ThinkingLength
import org.sumidoku.android.core.network.translation.ThinkingProviderKey
import org.sumidoku.android.core.network.translation.TranslationPrompt
import org.sumidoku.android.core.translation.model.MangaModelInfo
import org.sumidoku.android.core.translation.model.MangaTranslationLanguage
import org.sumidoku.android.core.translation.model.ModelStatus
import org.sumidoku.android.core.translation.model.TranslationProvider
import org.sumidoku.android.core.ui.SettingsGroupCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslationSettingsScreen(
    onBack: () -> Unit = {},
    viewModel: TranslationSettingsViewModel = hiltViewModel(),
) {
    val prefs by viewModel.preferences.collectAsState()
    val activeProfileId by viewModel.activeProfileId.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val statuses by viewModel.modelStatus.collectAsState()
    val progress by viewModel.modelProgress.collectAsState()
    val message by viewModel.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var editing by remember { mutableStateOf<TranslationProvider?>(null) }
    var adding by remember { mutableStateOf(false) }
    var managingRole by remember { mutableStateOf<String?>(null) }
    var customPrompt by rememberSaveable { mutableStateOf(prefs.customPrompt) }

    LaunchedEffect(prefs.customPrompt) {
        customPrompt = prefs.customPrompt
    }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); viewModel.consumeMessage() }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.translation_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.misc_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsGroupCard {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.translation_enable), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.translation_privacy_hint), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = prefs.enabled, onCheckedChange = viewModel::setEnabled)
                    }
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.translation_auto), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.translation_auto_hint), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = prefs.autoTranslate,
                            onCheckedChange = viewModel::setAutoTranslate,
                            enabled = prefs.enabled,
                        )
                    }
                }
            }
            item {
                SettingsGroupCard {
                    Text(
                        stringResource(R.string.translation_providers),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    providers.forEach { provider ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = prefs.providerId == provider.id, onClick = { viewModel.setProvider(provider.id) })
                            Column(Modifier.weight(1f)) {
                                Text(provider.displayName, style = MaterialTheme.typography.bodyLarge)
                                Text("${provider.format.name} · ${provider.model}", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { editing = provider }) { Text(stringResource(R.string.translation_edit)) }
                            IconButton(onClick = { viewModel.deleteProvider(provider.id) }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.translation_delete))
                            }
                        }
                    }
                    TextButton(onClick = { adding = true }, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Text(stringResource(R.string.translation_add_provider))
                    }
                }
            }
            item {
                SettingsGroupCard {
                    Text(
                        stringResource(R.string.translation_models),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    ModelRoleRow(
                        title = stringResource(R.string.translation_detector),
                        selectedName = viewModel.catalog.firstOrNull {
                            it.role == "detector" && it.id == prefs.detectorModelId &&
                                statuses[it.id] == ModelStatus.Ready
                        }?.name,
                        onClick = { managingRole = "detector" },
                    )
                    ModelRoleRow(
                        title = stringResource(R.string.translation_recognizer),
                        selectedName = viewModel.catalog.firstOrNull {
                            it.role == "recognizer" && it.id == prefs.recognizerModelId &&
                                statuses[it.id] == ModelStatus.Ready
                        }?.name,
                        onClick = { managingRole = "recognizer" },
                    )
                }
            }
            item {
                SettingsGroupCard {
                    if (activeProfileId != null) {
                        Text(
                            stringResource(R.string.translation_profile_override_hint),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        TextButton(
                            onClick = viewModel::clearProfileOverride,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Text(stringResource(R.string.translation_profile_override_reset))
                        }
                    }
                    LanguagePicker(
                        title = stringResource(R.string.translation_source_language),
                        value = prefs.sourceLanguage,
                        onChange = { viewModel.setLanguages(it, prefs.targetLanguage) },
                    )
                    LanguagePicker(
                        title = stringResource(R.string.translation_target_language),
                        value = prefs.targetLanguage,
                        onChange = { viewModel.setLanguages(prefs.sourceLanguage, it) },
                    )
                    Text(
                        stringResource(R.string.translation_chapter_language_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.translation_include_metadata), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.translation_include_metadata_hint), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = prefs.includeMetadata, onCheckedChange = viewModel::setIncludeMetadata)
                    }
                }
            }
            item {
                SettingsGroupCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            stringResource(R.string.translation_custom_prompt),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(R.string.translation_custom_prompt_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = customPrompt,
                            onValueChange = {
                                customPrompt = it.take(TranslationPrompt.MAX_CUSTOM_PROMPT_LENGTH)
                            },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            placeholder = { Text(stringResource(R.string.translation_custom_prompt_placeholder)) },
                            minLines = 3,
                            maxLines = 6,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${customPrompt.length} / ${TranslationPrompt.MAX_CUSTOM_PROMPT_LENGTH}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { customPrompt = prefs.customPrompt },
                                enabled = customPrompt != prefs.customPrompt,
                            ) {
                                Text(stringResource(R.string.translation_cancel))
                            }
                            Button(
                                onClick = {
                                    val normalized = TranslationPrompt.normalizeCustomPrompt(customPrompt)
                                    customPrompt = normalized
                                    viewModel.setCustomPrompt(normalized)
                                },
                                enabled = TranslationPrompt.normalizeCustomPrompt(customPrompt) != prefs.customPrompt,
                            ) {
                                Text(stringResource(R.string.translation_custom_prompt_save))
                            }
                        }
                    }
                }
            }
            item {
                OutlinedButton(onClick = viewModel::clearCache, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.translation_clear_cache))
                }
            }
        }
    }

    if (adding || editing != null) {
        ProviderDialog(
            initial = editing,
            viewModel = viewModel,
            onDismiss = { adding = false; editing = null },
            onSave = { provider ->
                viewModel.saveProvider(provider)
                adding = false
                editing = null
            },
        )
    }
    managingRole?.let { role ->
        ModelManagementDialog(
            role = role,
            models = viewModel.catalog.filter { it.role == role },
            statuses = statuses,
            progress = progress,
            selectedId = if (role == "detector") prefs.detectorModelId else prefs.recognizerModelId,
            onDownload = viewModel::downloadModel,
            onSelect = viewModel::selectModel,
            onDelete = viewModel::deleteModel,
            onDismiss = { managingRole = null },
        )
    }
}

@Composable
private fun ModelRoleRow(title: String, selectedName: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                selectedName ?: stringResource(R.string.translation_model_not_selected),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
    }
}

@Composable
private fun ModelManagementDialog(
    role: String,
    models: List<MangaModelInfo>,
    statuses: Map<String, ModelStatus>,
    progress: Map<String, Float>,
    selectedId: String?,
    onDownload: (MangaModelInfo) -> Unit,
    onSelect: (MangaModelInfo) -> Unit,
    onDelete: (MangaModelInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val downloaded = models.filter { statuses[it.id] == ModelStatus.Ready }
    val available = models.filter { statuses[it.id] != ModelStatus.Ready }
    var pendingDelete by remember { mutableStateOf<MangaModelInfo?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(
                if (role == "detector") R.string.translation_detector else R.string.translation_recognizer
            ))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.translation_downloaded_models), style = MaterialTheme.typography.titleSmall)
                if (downloaded.isEmpty()) {
                    Text(
                        stringResource(R.string.translation_no_models_downloaded),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                downloaded.forEach { info ->
                    ModelRow(
                        info = info,
                        status = ModelStatus.Ready,
                        progress = 1f,
                        selected = info.id == selectedId,
                        onDownload = { onDownload(info) },
                        onSelect = { onSelect(info) },
                        onDelete = { pendingDelete = info },
                    )
                }
                Text(stringResource(R.string.translation_available_models), style = MaterialTheme.typography.titleSmall)
                if (available.isEmpty()) {
                    Text(
                        stringResource(R.string.translation_no_additional_models),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                available.forEach { info ->
                    ModelRow(
                        info = info,
                        status = statuses[info.id] ?: ModelStatus.NotDownloaded,
                        progress = progress[info.id] ?: 0f,
                        selected = false,
                        onDownload = { onDownload(info) },
                        onSelect = { onSelect(info) },
                        onDelete = { pendingDelete = info },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.translation_close)) }
        },
    )

    pendingDelete?.let { info ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.translation_delete_model)) },
            text = { Text(stringResource(R.string.translation_delete_model_confirmation, info.name)) },
            confirmButton = {
                TextButton(onClick = { onDelete(info); pendingDelete = null }) {
                    Text(stringResource(R.string.translation_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.translation_cancel))
                }
            },
        )
    }
}

@Composable
private fun ModelRow(
    info: MangaModelInfo,
    status: ModelStatus,
    progress: Float,
    selected: Boolean,
    onDownload: () -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(info.name, style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(
                R.string.translation_model_detail,
                info.files.sumOf { it.bytes } / (1024f * 1024f),
                info.license,
            ),
            style = MaterialTheme.typography.bodySmall,
        )
        if (info.languageCodes.isNotEmpty()) {
            Text(
                stringResource(R.string.translation_model_languages, info.languageCodes.joinToString(" / ")),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        info.comment?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        if (status == ModelStatus.Downloading) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (status) {
                ModelStatus.Ready -> {
                    TextButton(onClick = onSelect, enabled = !selected) {
                        Text(stringResource(if (selected) R.string.translation_model_selected else R.string.translation_model_use))
                    }
                    TextButton(onClick = onDelete) { Text(stringResource(R.string.translation_delete)) }
                }
                ModelStatus.Downloading -> Unit
                else -> TextButton(onClick = onDownload) { Text(stringResource(R.string.translation_model_download)) }
            }
        }
    }
}

@Composable
private fun thinkingLengthLabel(prefValue: String): String = when (ThinkingLength.fromPref(prefValue)) {
    ThinkingLength.AUTO -> stringResource(R.string.translation_reasoning_auto)
    ThinkingLength.MINIMAL -> stringResource(R.string.translation_reasoning_minimal)
    ThinkingLength.LOW -> stringResource(R.string.translation_reasoning_low)
    ThinkingLength.MEDIUM -> stringResource(R.string.translation_reasoning_medium)
    ThinkingLength.HIGH -> stringResource(R.string.translation_reasoning_high)
    ThinkingLength.XHIGH -> stringResource(R.string.translation_reasoning_xhigh)
    ThinkingLength.MAX -> stringResource(R.string.translation_reasoning_max)
}

@Composable
private fun LanguagePicker(title: String, value: String, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { expanded = true }) { Text(MangaTranslationLanguage.displayName(value)) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MangaTranslationLanguage.COMMON_LANGUAGE_CODES.forEach { code ->
                DropdownMenuItem(
                    text = { Text(MangaTranslationLanguage.displayName(code)) },
                    onClick = { onChange(code); expanded = false },
                )
            }
        }
    }
}

@Composable
private fun ProviderDialog(
    initial: TranslationProvider?,
    viewModel: TranslationSettingsViewModel,
    onDismiss: () -> Unit,
    onSave: (TranslationProvider) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initial?.displayName ?: "") }
    var format by rememberSaveable { mutableStateOf(initial?.format ?: ProviderFormat.OpenAICompatible) }
    var formatMenu by remember { mutableStateOf(false) }
    var baseUrl by rememberSaveable { mutableStateOf(initial?.baseUrl ?: "https://api.openai.com") }
    // Do not place an unsaved secret in the saved-instance-state Bundle.
    var apiKey by remember { mutableStateOf(initial?.apiKey ?: "") }
    var model by rememberSaveable { mutableStateOf(initial?.model ?: "") }
    var enableThinking by remember { mutableStateOf(initial?.enableThinking ?: false) }
    var thinkingLength by rememberSaveable {
        mutableStateOf(initial?.thinkingLength ?: ThinkingLength.AUTO.prefValue)
    }
    var thinkingCapability by remember {
        mutableStateOf(initial?.thinkingCapability ?: ModelThinkingCapability())
    }
    var thinkingMenu by remember { mutableStateOf(false) }
    val observedThinking by ThinkingCapabilityRegistry.capabilities.collectAsState()
    val thinkingKey = remember(baseUrl, format, model) {
        ThinkingProviderKey(baseUrl.trim(), format, model.trim())
    }
    val rejectedEfforts = observedThinking[thinkingKey]?.rejectedEfforts.orEmpty()
    val supportedThinkingLengths = remember(format, thinkingCapability, rejectedEfforts) {
        ThinkingCapability.supportedLengths(format, thinkingCapability, rejectedEfforts)
    }
    val alwaysThinks = ThinkingCapability.alwaysThinks(format, thinkingCapability, rejectedEfforts)
    LaunchedEffect(baseUrl, model, format) {
        if (baseUrl.trim() != initial?.baseUrl || model.trim() != initial?.model) {
            thinkingCapability = ModelThinkingCapability()
        }
        if (baseUrl.isBlank() || model.isBlank()) return@LaunchedEffect
        delay(400)
        viewModel.lookupModelCapabilities(baseUrl.trim(), model.trim())?.let { thinkingCapability = it }
    }
    LaunchedEffect(alwaysThinks) { if (alwaysThinks) enableThinking = true }
    LaunchedEffect(enableThinking, supportedThinkingLengths) {
        if (enableThinking && thinkingLength !in supportedThinkingLengths.map { it.prefValue }) {
            thinkingLength = ThinkingLength.AUTO.prefValue
        }
    }
    var modelMenu by remember { mutableStateOf(false) }
    val available by viewModel.availableModels.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val valid = name.isNotBlank() && baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.translation_add_provider else R.string.translation_edit)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.translation_provider_name)) }, singleLine = true)
                TextButton(onClick = { formatMenu = true }) {
                    Text(stringResource(R.string.translation_protocol, format.name))
                }
                DropdownMenu(expanded = formatMenu, onDismissRequest = { formatMenu = false }) {
                    ProviderFormat.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.name) },
                            onClick = {
                                format = option
                                if (option == ProviderFormat.Gemini && baseUrl == "https://api.openai.com") {
                                    baseUrl = "https://generativelanguage.googleapis.com"
                                }
                                formatMenu = false
                            },
                        )
                    }
                }
                OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text(stringResource(R.string.translation_base_url)) }, singleLine = true)
                OutlinedTextField(
                    apiKey, { apiKey = it }, label = { Text(stringResource(R.string.translation_api_key)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                )
                OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.translation_model)) }, singleLine = true)
                if (available.isNotEmpty()) {
                    TextButton(onClick = { modelMenu = true }) { Text(stringResource(R.string.translation_choose_model)) }
                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        available.forEach { id ->
                            DropdownMenuItem(text = { Text(id) }, onClick = { model = id; modelMenu = false })
                        }
                    }
                }
                if (thinkingCapability.reasoning != false) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.translation_enable_thinking))
                            if (alwaysThinks) {
                                Text(
                                    stringResource(R.string.translation_always_thinks),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        Switch(
                            checked = enableThinking || alwaysThinks,
                            onCheckedChange = { enableThinking = it },
                            enabled = !alwaysThinks,
                        )
                    }
                    if (enableThinking || alwaysThinks) {
                        Box {
                            TextButton(onClick = { thinkingMenu = true }) {
                                Text(thinkingLengthLabel(thinkingLength))
                            }
                            DropdownMenu(expanded = thinkingMenu, onDismissRequest = { thinkingMenu = false }) {
                                supportedThinkingLengths.forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text(thinkingLengthLabel(option.prefValue)) },
                                        onClick = { thinkingLength = option.prefValue; thinkingMenu = false },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        stringResource(R.string.translation_thinking_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { viewModel.fetchModels(baseUrl, apiKey, format) }, enabled = !busy && baseUrl.isNotBlank() && apiKey.isNotBlank()) {
                        Text(stringResource(R.string.translation_fetch_models))
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.testTranslation(
                                baseUrl, apiKey, model, format, enableThinking || alwaysThinks,
                                ThinkingLength.fromPref(thinkingLength), thinkingCapability,
                            )
                        },
                        enabled = !busy && valid,
                    ) {
                        Text(stringResource(R.string.translation_test))
                    }
                }
                if (busy) CircularProgressIndicator()
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        TranslationProvider(
                            id = initial?.id ?: UUID.randomUUID().toString(),
                            displayName = name.trim(), format = format, baseUrl = baseUrl.trim(),
                            apiKey = apiKey.trim(), model = model.trim(),
                            enableThinking = enableThinking || alwaysThinks,
                            thinkingLength = thinkingLength,
                            thinkingCapability = thinkingCapability,
                        ),
                    )
                },
                enabled = valid,
            ) { Text(stringResource(R.string.translation_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.translation_cancel)) } },
    )
}
