package com.copiloto.feature.diagnostics.di

import com.copiloto.feature.diagnostics.DiagnosticsViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val diagnosticsModule = module {
    viewModel {
        DiagnosticsViewModel(
            context = androidContext(),
            configRepo = get(),
            statusHolder = get(),
            logger = get(),
            settingsStore = get(),
            statusChecker = get(),
            triggerRepo = get(),
            thermalGovernor = get(),
            sttAudioStore = get(),
            audioPlayer = get(),
        )
    }
}
