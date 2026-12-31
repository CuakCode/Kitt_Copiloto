package com.copiloto.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CarProfileDao {
    @Query("SELECT * FROM car_profiles ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<CarProfileEntity>>

    @Query("SELECT * FROM car_profiles WHERE enabled = 1")
    suspend fun getEnabled(): List<CarProfileEntity>

    @Query("SELECT * FROM car_profiles WHERE macAddress = :macAddress LIMIT 1")
    suspend fun findByMac(macAddress: String): CarProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: CarProfileEntity): Long

    @Update
    suspend fun update(profile: CarProfileEntity)

    @Query("DELETE FROM car_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface TriggerDao {
    @Query("SELECT * FROM trigger_profiles ORDER BY updatedAt DESC")
    fun observeProfiles(): Flow<List<TriggerProfileEntity>>

    @Query("SELECT * FROM trigger_profiles ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestProfile(): TriggerProfileEntity?

    @Query("SELECT * FROM trigger_profiles WHERE id = :id LIMIT 1")
    suspend fun getProfile(id: Long): TriggerProfileEntity?

    @Query("SELECT * FROM trigger_samples WHERE triggerId = :triggerId ORDER BY id")
    suspend fun getSamples(triggerId: Long): List<TriggerSampleEntity>

    @Insert
    suspend fun insertProfile(profile: TriggerProfileEntity): Long

    @Insert
    suspend fun insertSamples(samples: List<TriggerSampleEntity>)

    @Query("DELETE FROM trigger_profiles")
    suspend fun deleteAllProfiles()

    @Transaction
    suspend fun replaceProfile(profile: TriggerProfileEntity, samples: List<TriggerSampleEntity>): Long {
        deleteAllProfiles()
        val newId = insertProfile(profile.copy(id = 0))
        insertSamples(samples.map { it.copy(id = 0, triggerId = newId) })
        return newId
    }
}

@Dao
interface PhoneticAliasDao {
    @Query("SELECT * FROM phonetic_aliases ORDER BY aliasNorm")
    fun observeAll(): Flow<List<PhoneticAliasEntity>>

    @Query("SELECT * FROM phonetic_aliases WHERE kind = :kind ORDER BY aliasNorm")
    suspend fun getByKind(kind: String): List<PhoneticAliasEntity>

    @Query("SELECT * FROM phonetic_aliases WHERE kind = :kind ORDER BY aliasNorm")
    fun observeByKind(kind: String): Flow<List<PhoneticAliasEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(alias: PhoneticAliasEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(aliases: List<PhoneticAliasEntity>)

    @Query("DELETE FROM phonetic_aliases WHERE aliasNorm = :aliasNorm")
    suspend fun delete(aliasNorm: String)
}

@Dao
interface CommandStatDao {
    @Query("SELECT * FROM command_stats WHERE commandId = :commandId AND phraseHash = :phraseHash LIMIT 1")
    suspend fun find(commandId: String, phraseHash: String): CommandStatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(stat: CommandStatEntity): Long

    @Query("SELECT * FROM command_stats ORDER BY count DESC LIMIT :limit")
    suspend fun topCommands(limit: Int): List<CommandStatEntity>
}
