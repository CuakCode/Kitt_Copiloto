package com.copiloto.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.common.runCatchingApp
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Database(
    entities = [
        CarProfileEntity::class,
        TriggerProfileEntity::class,
        TriggerSampleEntity::class,
        PhoneticAliasEntity::class,
        CommandStatEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class CopilotoDatabase : RoomDatabase() {
    abstract fun carProfileDao(): CarProfileDao
    abstract fun triggerDao(): TriggerDao
    abstract fun phoneticAliasDao(): PhoneticAliasDao
    abstract fun commandStatDao(): CommandStatDao
}

/**
 * Clave de cifrado de la base de datos protegida por Android Keystore (AES-256-GCM).
 * La clave maestra nunca sale del Keystore; en preferencias solo se guarda el sobre cifrado.
 */
interface DatabasePassphraseProvider {
    fun getOrCreate(): AppResult<ByteArray>
}

class KeystorePassphraseProvider(
    context: Context,
    private val prefsName: String = "copiloto_secure",
    private val keyAlias: String = "copiloto_db_kek_v1",
) : DatabasePassphraseProvider {

    private val appContext = context.applicationContext

    override fun getOrCreate(): AppResult<ByteArray> = runCatchingApp({ AppError.Database("No se pudo obtener la clave de base de datos: ${it.message}", it) }) {
        val prefs = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val stored = prefs.getString(PREF_DB_KEY, null)
        if (stored != null) {
            decrypt(stored)
        } else {
            val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val encrypted = encrypt(passphrase)
            if (!prefs.edit().putString(PREF_DB_KEY, encrypted).commit()) {
                throw IllegalStateException("No se pudo persistir la clave cifrada")
            }
            passphrase
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plain: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): ByteArray {
        val combined = Base64.decode(stored, Base64.NO_WRAP)
        require(combined.isNotEmpty()) { "Sobre de clave vacío" }
        val ivSize = combined[0].toInt() and 0xFF
        require(ivSize in 12..16 && combined.size > 1 + ivSize) { "Sobre de clave corrupto" }
        val iv = combined.copyOfRange(1, 1 + ivSize)
        val ciphertext = combined.copyOfRange(1 + ivSize, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREF_DB_KEY = "db_passphrase_v1"
    }
}

/**
 * Migración explícita v1 -> v2: añade pipelineId/embeddingDim/melModelSha256 a las plantillas
 * y embeddingCount/embeddingDim a las muestras, conservando coches, alias, ajustes y las
 * plantillas antiguas (marcadas como `legacy_logmel_v1`, que el repositorio no puntúa).
 */
object CopilotoMigrations {
    val MIGRATION_1_2_SQL: List<String> = listOf(
        "ALTER TABLE trigger_profiles ADD COLUMN pipelineId TEXT NOT NULL DEFAULT 'legacy_logmel_v1'",
        "ALTER TABLE trigger_profiles ADD COLUMN embeddingDim INTEGER NOT NULL DEFAULT 64",
        "ALTER TABLE trigger_profiles ADD COLUMN melModelSha256 TEXT",
        "ALTER TABLE trigger_samples ADD COLUMN embeddingCount INTEGER NOT NULL DEFAULT 1",
        "ALTER TABLE trigger_samples ADD COLUMN embeddingDim INTEGER NOT NULL DEFAULT 64",
    )

    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_1_2_SQL) db.execSQL(sql)
        }
    }

    /** Migración explícita v2 -> v3: columnas opcionales para identificar contacto exacto. */
    val MIGRATION_2_3_SQL: List<String> = listOf(
        "ALTER TABLE phonetic_aliases ADD COLUMN contactLookupKey TEXT",
        "ALTER TABLE phonetic_aliases ADD COLUMN contactPhone TEXT",
        "ALTER TABLE phonetic_aliases ADD COLUMN contactLabel TEXT",
    )

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (sql in MIGRATION_2_3_SQL) db.execSQL(sql)
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}

object CopilotoDatabaseFactory {

    const val DATABASE_NAME = "copiloto.db"

    fun create(
        context: Context,
        passphraseProvider: DatabasePassphraseProvider = KeystorePassphraseProvider(context),
    ): AppResult<CopilotoDatabase> {
        val passphrase = when (val result = passphraseProvider.getOrCreate()) {
            is AppResult.Success -> result.value
            is AppResult.Failure -> return result
        }
        return runCatchingApp({ AppError.Database("No se pudo abrir la base de datos cifrada: ${it.message}", it) }) {
            System.loadLibrary("sqlcipher")
            val factory = SupportOpenHelperFactory(passphrase)
            Room.databaseBuilder(context.applicationContext, CopilotoDatabase::class.java, DATABASE_NAME)
                .openHelperFactory(factory)
                .addMigrations(*CopilotoMigrations.ALL)
                .build()
        }
    }
}
