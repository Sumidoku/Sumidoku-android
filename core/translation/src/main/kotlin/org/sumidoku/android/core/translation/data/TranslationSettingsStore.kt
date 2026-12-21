package org.sumidoku.android.core.translation.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.sumidoku.android.core.network.translation.TranslationPrompt
import org.sumidoku.android.core.network.translation.TranslationReasoningEffort
import org.sumidoku.android.core.translation.model.TranslationPreferences
import org.sumidoku.android.core.translation.model.TranslationProfileOverride
import org.sumidoku.android.core.translation.model.TranslationProvider
import org.sumidoku.android.core.translation.model.forProfile

private val Context.translationSettings by preferencesDataStore(name = "manga_translation")

/** Provider credentials and local models are device-level; reading defaults can be overridden per server. */
@Singleton
class TranslationSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
    private val secrets: SecretStore,
) {
    private val store = context.translationSettings
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val preferences: Flow<TranslationPreferences> = store.data.map { values ->
        values[PREFERENCES_KEY]?.let { raw ->
            runCatching { json.decodeFromString<TranslationPreferences>(raw) }.getOrNull()
        } ?: TranslationPreferences()
    }

    val providers: Flow<List<TranslationProvider>> = store.data.map { values ->
        decodeProviders(values[PROVIDERS_KEY]).map { it.copy(apiKey = secrets.decrypt(it.apiKey)) }
    }

    fun preferencesFor(profileId: Long?): Flow<TranslationPreferences> =
        preferences.map { it.forProfile(profileId) }

    suspend fun currentPreferences(profileId: Long? = null): TranslationPreferences =
        preferences.first().forProfile(profileId)

    suspend fun setPreferences(update: (TranslationPreferences) -> TranslationPreferences) {
        store.edit { values ->
            val current = values[PREFERENCES_KEY]?.let { raw ->
                runCatching { json.decodeFromString<TranslationPreferences>(raw) }.getOrNull()
            } ?: TranslationPreferences()
            values[PREFERENCES_KEY] = json.encodeToString(update(current))
        }
    }

    private suspend fun setProfileOverride(
        profileId: Long,
        update: (TranslationProfileOverride) -> TranslationProfileOverride,
    ) = setPreferences { root ->
        val key = profileId.toString()
        val updated = update(root.profileOverrides[key] ?: TranslationProfileOverride())
        root.copy(profileOverrides = root.profileOverrides + (key to updated))
    }

    suspend fun clearProfileOverride(profileId: Long) = setPreferences { root ->
        root.copy(profileOverrides = root.profileOverrides - profileId.toString())
    }

    suspend fun setEnabled(enabled: Boolean) = setPreferences { it.copy(enabled = enabled) }
    suspend fun setAutoTranslate(enabled: Boolean) = setPreferences { it.copy(autoTranslate = enabled) }

    suspend fun setProvider(id: String?, profileId: Long? = null) {
        if (profileId == null) setPreferences { it.copy(providerId = id) }
        else setProfileOverride(profileId) { it.copy(providerId = id) }
    }

    suspend fun setLanguages(source: String, target: String, profileId: Long? = null) {
        if (profileId == null) {
            setPreferences { it.copy(sourceLanguage = source, targetLanguage = target) }
        } else {
            setProfileOverride(profileId) { it.copy(sourceLanguage = source, targetLanguage = target) }
        }
    }

    suspend fun setIncludeMetadata(enabled: Boolean, profileId: Long? = null) {
        if (profileId == null) setPreferences { it.copy(includeMetadata = enabled) }
        else setProfileOverride(profileId) { it.copy(includeMetadata = enabled) }
    }

    suspend fun setCustomPrompt(prompt: String, profileId: Long? = null) {
        val normalized = TranslationPrompt.normalizeCustomPrompt(prompt)
        if (profileId == null) setPreferences { it.copy(customPrompt = normalized) }
        else setProfileOverride(profileId) { it.copy(customPrompt = normalized) }
    }

    suspend fun setReasoningEffort(effort: TranslationReasoningEffort, profileId: Long? = null) {
        if (profileId == null) setPreferences { it.copy(reasoningEffort = effort) }
        else setProfileOverride(profileId) { it.copy(reasoningEffort = effort) }
    }

    suspend fun setModels(detectorId: String?, recognizerId: String?) =
        setPreferences { it.copy(detectorModelId = detectorId, recognizerModelId = recognizerId) }

    suspend fun currentProvider(profileId: Long? = null): TranslationProvider? {
        val selected = currentPreferences(profileId).providerId ?: return null
        return providers.first().firstOrNull { it.id == selected }
    }

    suspend fun upsertProvider(provider: TranslationProvider) {
        store.edit { values ->
            val current = decodeProviders(values[PROVIDERS_KEY]).toMutableList()
            val secured = provider.copy(apiKey = secrets.encrypt(provider.apiKey))
            val index = current.indexOfFirst { it.id == provider.id }
            if (index >= 0) current[index] = secured else current += secured
            values[PROVIDERS_KEY] = json.encodeToString(current)
        }
        if (currentPreferences().providerId == null) setProvider(provider.id)
    }

    suspend fun deleteProvider(id: String) {
        store.edit { values ->
            values[PROVIDERS_KEY] = json.encodeToString(
                decodeProviders(values[PROVIDERS_KEY]).filterNot { it.id == id },
            )
        }
        setPreferences { root ->
            root.copy(
                profileOverrides = root.profileOverrides.mapValues { (_, override) ->
                    if (override.providerId == id) override.copy(providerId = null) else override
                },
            )
        }
        if (currentPreferences().providerId == id) setProvider(null)
    }

    private fun decodeProviders(raw: String?): List<TranslationProvider> =
        raw?.let { runCatching { json.decodeFromString<List<TranslationProvider>>(it) }.getOrNull() }.orEmpty()

    private companion object {
        val PREFERENCES_KEY = stringPreferencesKey("preferences")
        val PROVIDERS_KEY = stringPreferencesKey("providers")
    }
}
