package com.copiloto.feature.enrollment.di

import com.copiloto.core.ml.OpenWakeWordPipeline
import com.copiloto.feature.enrollment.EnrollmentSaver
import com.copiloto.feature.enrollment.EnrollmentViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val enrollmentModule = module {
    single {
        val configRepo: com.copiloto.core.config.ConfigRepository = get()
        val checker: com.copiloto.core.ml.ModelCatalogStatusChecker = get()
        EnrollmentSaver(
            triggerRepo = get(),
            logger = get(),
            statusHolder = get(),
            pipelineReadyProvider = { OpenWakeWordPipeline.status(checker, configRepo.modelsCatalog.value).ready },
        )
    }
    viewModel {
        EnrollmentViewModel(
            context = androidContext(),
            configRepo = get(),
            statusChecker = get(),
            logger = get(),
            saver = get(),
        )
    }
}
