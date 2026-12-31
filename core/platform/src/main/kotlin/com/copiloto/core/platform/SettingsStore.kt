package com.copiloto.core.platform

import android.content.Context
import androidx.datastore.core.DataStore
import com.copiloto.core.designsystem.AppPalette
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class SettingsSnapshot(
    val passengerMode: Boolean,
    val explicitCallConfirmation: Boolean,
    val saveTranscriptRam: Boolean,
    val logLevel: String,
    val extraBlockedPackages: Set<String>,
    val audioMode: String = AudioMode.STANDARD.id,
    val transcribeChime: Boolean = true,
    val palette: String = AppPalette.DEFAULT.id,
)

/** Preferencias no sensibles del usuario en DataStore (Jetpack, sin red). */
class SettingsStore(
    context: Context,
    scope: CoroutineScope,
) {
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = scope,
        produceFile = { context.applicationContext.preferencesDataStoreFile(FILE_NAME) },
    )

    private val safeData: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val passengerMode: Flow<Boolean> = safeData.map { it[KEY_PASSENGER_MODE] ?: false }
    val explicitCallConfirmation: Flow<Boolean> = safeData.map { it[KEY_EXPLICIT_CALL_CONFIRM] ?: false }
    val saveTranscriptRam: Flow<Boolean> = safeData.map { it[KEY_SAVE_TRANSCRIPT_RAM] ?: false }
    val logLevel: Flow<String> = safeData.map { it[KEY_LOG_LEVEL] ?: "INFO" }
    val preferredSttMode: Flow<String> = safeData.map { it[KEY_PREFERRED_STT_MODE] ?: "AUTO" }
    val audioMode: Flow<String> = safeData.map { AudioMode.fromId(it[KEY_AUDIO_MODE]).id }
    val transcribeChime: Flow<Boolean> = safeData.map { it[KEY_TRANSCRIBE_CHIME] ?: true }
    val palette: Flow<String> = safeData.map { AppPalette.fromId(it[KEY_PALETTE]).id }
    val extraBlockedPackages: Flow<Set<String>> = safeData.map { it[KEY_EXTRA_BLOCKED] ?: emptySet() }

    suspend fun setPassengerMode(enabled: Boolean) = dataStore.edit { it[KEY_PASSENGER_MODE] = enabled }
    suspend fun setExplicitCallConfirmation(enabled: Boolean) = dataStore.edit { it[KEY_EXPLICIT_CALL_CONFIRM] = enabled }
    suspend fun setSaveTranscriptRam(enabled: Boolean) = dataStore.edit { it[KEY_SAVE_TRANSCRIPT_RAM] = enabled }
    suspend fun setLogLevel(level: String) = dataStore.edit { it[KEY_LOG_LEVEL] = level }
    suspend fun setPreferredSttMode(mode: String) = dataStore.edit { it[KEY_PREFERRED_STT_MODE] = mode }
    suspend fun setAudioMode(mode: String) = dataStore.edit { it[KEY_AUDIO_MODE] = AudioMode.fromId(mode).id }
    suspend fun setTranscribeChime(enabled: Boolean) = dataStore.edit { it[KEY_TRANSCRIBE_CHIME] = enabled }
    suspend fun setPalette(paletteId: String) = dataStore.edit { it[KEY_PALETTE] = AppPalette.fromId(paletteId).id }

    suspend fun addBlockedPackage(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        dataStore.edit { prefs ->
            val current = prefs[KEY_EXTRA_BLOCKED] ?: emptySet()
            prefs[KEY_EXTRA_BLOCKED] = current + clean
        }
    }

    suspend fun removeBlockedPackage(packageName: String) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_EXTRA_BLOCKED] ?: emptySet()
            prefs[KEY_EXTRA_BLOCKED] = current - packageName
        }
    }

    suspend fun snapshot(): SettingsSnapshot = SettingsSnapshot(
        passengerMode = passengerMode.first(),
        explicitCallConfirmation = explicitCallConfirmation.first(),
        saveTranscriptRam = saveTranscriptRam.first(),
        logLevel = logLevel.first(),
        extraBlockedPackages = extraBlockedPackages.first(),
        audioMode = audioMode.first(),
        transcribeChime = transcribeChime.first(),
        palette = palette.first(),
    )

    companion object {
        const val FILE_NAME = "copiloto_settings"
        private val KEY_PASSENGER_MODE = booleanPreferencesKey("passenger_mode")
        private val KEY_EXPLICIT_CALL_CONFIRM = booleanPreferencesKey("explicit_call_confirmation")
        private val KEY_SAVE_TRANSCRIPT_RAM = booleanPreferencesKey("save_transcript_ram")
        private val KEY_LOG_LEVEL = stringPreferencesKey("log_level")
        private val KEY_PREFERRED_STT_MODE = stringPreferencesKey("preferred_stt_mode")
        private val KEY_AUDIO_MODE = stringPreferencesKey("audio_mode")
        private val KEY_TRANSCRIBE_CHIME = booleanPreferencesKey("transcribe_chime")
        private val KEY_PALETTE = stringPreferencesKey("palette_id")
        private val KEY_EXTRA_BLOCKED = stringSetPreferencesKey("extra_blocked_packages")
    }
}
