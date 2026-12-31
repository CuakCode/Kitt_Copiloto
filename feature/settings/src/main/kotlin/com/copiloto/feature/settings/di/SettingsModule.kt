package com.copiloto.feature.settings.di

import com.copiloto.core.platform.PermissionUtils
import com.copiloto.feature.settings.AliasAutocompleteViewModel
import com.copiloto.feature.settings.AndroidInstalledAppsLookup
import com.copiloto.feature.settings.BluetoothDevicePickerViewModel
import com.copiloto.feature.settings.BlockedPackageRepository
import com.copiloto.feature.settings.InstalledAppsLookup
import com.copiloto.feature.settings.NotificationAppsViewModel
import com.copiloto.feature.settings.SettingsBlockedPackageRepository
import com.copiloto.feature.settings.SettingsViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val settingsModule = module {
    single<InstalledAppsLookup> { AndroidInstalledAppsLookup(androidContext()) }
    single<BlockedPackageRepository> { SettingsBlockedPackageRepository(get()) }
    viewModel {
        NotificationAppsViewModel(lookup = get(), repository = get())
    }
    viewModel {
        BluetoothDevicePickerViewModel(provider = get())
    }
    viewModel {
        AliasAutocompleteViewModel(
            contactsLookup = get(),
            hasContactsPermission = { PermissionUtils.hasReadContacts(androidContext()) },
        )
    }
    viewModel {
        SettingsViewModel(
            context = androidContext(),
            configRepo = get(),
            settingsStore = get(),
            carProfileRepo = get(),
            aliasRepo = get(),
            importer = get(),
            statusChecker = get(),
            companionHelper = get(),
            thermalGovernor = get(),
            statusHolder = get(),
            logger = get(),
        )
    }
}
