package com.copiloto.core.config

import android.content.res.AssetManager
import java.io.File

class AndroidConfigAssetSource(private val assetManager: AssetManager) : ConfigAssetSource {
    override fun read(name: String): String? = runCatching {
        assetManager.open("config/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrNull()
}

fun configOverrideStore(filesDir: File): ConfigOverrideStore = FileConfigOverrideStore(File(filesDir, "config"))
