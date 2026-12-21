package org.sumidoku.android.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.sumidoku.android.core.data.ServerProfileRepository
import org.sumidoku.android.core.network.translation.ModelThinkingCapability
import org.sumidoku.android.core.network.translation.ModelsDevDirectory
import org.sumidoku.android.core.network.translation.OpenAiProviderConfig
import org.sumidoku.android.core.network.translation.ProviderFormat
import org.sumidoku.android.core.network.translation.TranslationPrompt
import org.sumidoku.android.core.network.translation.TranslationProviderClient
import org.sumidoku.android.core.network.translation.TranslationReasoningEffort
import org.sumidoku.android.core.network.translation.TranslationSegment
import org.sumidoku.android.core.network.translation.ThinkingLength
import org.sumidoku.android.core.translation.data.TranslationSettingsStore
import org.sumidoku.android.core.translation.data.TranslationStore
import org.sumidoku.android.core.translation.inference.BuiltInModels
import org.sumidoku.android.core.translation.inference.ModelManager
import org.sumidoku.android.core.translation.localizedFailureMessage
import org.sumidoku.android.core.translation.model.MangaModelInfo
import org.sumidoku.android.core.translation.model.ModelStatus
import org.sumidoku.android.core.translation.model.TranslationPreferences
import org.sumidoku.android.core.translation.model.TranslationProvider
import org.sumidoku.android.core.translation.model.forProfile

@HiltViewModel
class TranslationSettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val settings: TranslationSettingsStore,
    private val models: ModelManager,
    private val translations: TranslationStore,
    private val profiles: ServerProfileRepository,
    private val client: TranslationProviderClient,
    private val modelsDev: ModelsDevDirectory,
) : ViewModel() {
    val activeProfileId: StateFlow<Long?> = profiles.activeProfile.map { it?.id }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val preferences: StateFlow<TranslationPreferences> = combine(
        settings.preferences, profiles.activeProfile,
    ) { prefs, profile -> prefs.forProfile(profile?.id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TranslationPreferences())
    val providers: StateFlow<List<TranslationProvider>> = settings.providers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val modelStatus: StateFlow<Map<String, ModelStatus>> = models.status
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val modelProgress: StateFlow<Map<String, Float>> = models.progress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val catalog: List<MangaModelInfo> = BuiltInModels.all

    private val _availableModels = MutableStateFlow<List<String>>(emptyList())
    val availableModels: StateFlow<List<String>> = _availableModels
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    init { models.refreshStatus() }

    fun setEnabled(enabled: Boolean) = launch { settings.setEnabled(enabled) }
    fun setAutoTranslate(enabled: Boolean) = launch { settings.setAutoTranslate(enabled) }
    fun setProvider(id: String?) = launch { settings.setProvider(id, currentProfileId()) }
    fun setLanguages(source: String, target: String) = launch {
        settings.setLanguages(source, target, currentProfileId())
    }
    fun setIncludeMetadata(enabled: Boolean) = launch {
        settings.setIncludeMetadata(enabled, currentProfileId())
    }
    fun setCustomPrompt(prompt: String) = launch { settings.setCustomPrompt(prompt, currentProfileId()) }
    fun setReasoningEffort(effort: TranslationReasoningEffort) = launch {
        settings.setReasoningEffort(effort, currentProfileId())
    }
    fun clearProfileOverride() = launch {
        currentProfileId()?.let { settings.clearProfileOverride(it) }
    }
    fun consumeMessage() { _message.value = null }

    fun saveProvider(provider: TranslationProvider) = launch { settings.upsertProvider(provider) }
    fun deleteProvider(id: String) = launch { settings.deleteProvider(id) }

    fun downloadModel(info: MangaModelInfo) {
        runCatching { models.enqueueDownload(info) }
            .onSuccess { if (models.isReady(info)) selectModel(info) }
            .onFailure { _message.value = appContext.localizedFailureMessage(it) }
    }

    fun selectModel(info: MangaModelInfo) = launch {
        if (!models.isReady(info)) return@launch
        val current = settings.currentPreferences()
        if (info.role == "detector") {
            settings.setModels(info.id, current.recognizerModelId)
        } else {
            settings.setModels(current.detectorModelId, info.id)
        }
    }

    fun deleteModel(info: MangaModelInfo) = launch {
        models.delete(info)
        val current = settings.currentPreferences()
        settings.setModels(
            current.detectorModelId.takeUnless { it == info.id },
            current.recognizerModelId.takeUnless { it == info.id },
        )
        models.refreshStatus()
    }

    fun clearCache() = launch {
        profiles.activeProfile.first()?.let { translations.clearProfile(it.id) }
        _message.value = appContext.getString(R.string.translation_cache_cleared)
    }

    fun fetchModels(baseUrl: String, apiKey: String, format: ProviderFormat) = launch {
        _busy.value = true
        _message.value = null
        runCatching { client.fetchModels(OpenAiProviderConfig(baseUrl, apiKey, "", format)) }
            .onSuccess {
                _availableModels.value = it
                _message.value = appContext.getString(R.string.translation_models_loaded, it.size)
            }
            .onFailure { _availableModels.value = emptyList(); _message.value = appContext.localizedFailureMessage(it) }
        _busy.value = false
    }

    suspend fun lookupModelCapabilities(baseUrl: String, model: String): ModelThinkingCapability? =
        modelsDev.lookup(baseUrl, model)

    fun testTranslation(
        baseUrl: String,
        apiKey: String,
        model: String,
        format: ProviderFormat,
        enableThinking: Boolean,
        thinkingLength: ThinkingLength,
        thinkingCapability: ModelThinkingCapability,
    ) = launch {
        _busy.value = true
        _message.value = null
        val prefs = settings.currentPreferences(currentProfileId())
        runCatching {
            client.translate(
                OpenAiProviderConfig(
                    baseUrl, apiKey, model, format,
                    reasoningEffort = prefs.reasoningEffort,
                    enableThinking = enableThinking,
                    thinkingLength = thinkingLength,
                    thinkingCapability = thinkingCapability,
                ),
                listOf(TranslationSegment(1, "これはテストです。")),
                TranslationPrompt.systemPrompt(
                    prefs.sourceLanguage, prefs.targetLanguage, customPrompt = prefs.customPrompt,
                ),
            )
        }.onSuccess { result ->
            _message.value = result.joinToString(" / ") { it.text }.ifEmpty { "翻译成功" }
        }.onFailure { _message.value = appContext.localizedFailureMessage(it) }
        _busy.value = false
    }

    private suspend fun currentProfileId(): Long? = profiles.activeProfile.first()?.id

    private fun launch(block: suspend () -> Unit) = viewModelScope.launch { block() }
}
