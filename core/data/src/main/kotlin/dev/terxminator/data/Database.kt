package dev.terxminator.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** keyId != null: autentica con llave; si es null, con la contraseña cifrada. */
@Entity(
    tableName = "profiles",
    foreignKeys = [
        ForeignKey(
            entity = KeyEntity::class,
            parentColumns = ["id"],
            childColumns = ["keyId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("keyId")],
)
internal class ProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val label: String,
    val host: String,
    val port: Int,
    val username: String,
    val keyId: Long?,
    val encryptedPassword: ByteArray?,
    val startupCommand: String?,
)

@Entity(tableName = "ssh_keys")
internal class KeyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val label: String,
    val encryptedPem: ByteArray,
    val encryptedPassphrase: ByteArray?,
)

@Entity(tableName = "known_hosts", primaryKeys = ["host", "port", "type"])
internal class KnownHostEntity(
    val host: String,
    val port: Int,
    val type: String,
    val blob: String,
    val fingerprint: String,
)

internal class KeyLabel(val id: Long, val label: String, val hasPassphrase: Boolean)

@Dao
internal interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY label COLLATE NOCASE")
    fun observe(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun get(id: Long): ProfileEntity?

    @Query("SELECT * FROM profiles ORDER BY id")
    suspend fun all(): List<ProfileEntity>

    @Upsert
    suspend fun upsert(profile: ProfileEntity)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
internal interface KeyDao {
    @Query("SELECT id, label, encryptedPassphrase IS NOT NULL AS hasPassphrase FROM ssh_keys ORDER BY label COLLATE NOCASE")
    fun observe(): Flow<List<KeyLabel>>

    @Query("SELECT * FROM ssh_keys WHERE id = :id")
    suspend fun get(id: Long): KeyEntity?

    @Query("SELECT * FROM ssh_keys ORDER BY id")
    suspend fun all(): List<KeyEntity>

    @Insert
    suspend fun insert(key: KeyEntity): Long

    /** Las dos columnas a la vez: por separado, un corte dejaría la llave ilegible. */
    @Query("UPDATE ssh_keys SET encryptedPem = :pem, encryptedPassphrase = :passphrase WHERE id = :id")
    suspend fun replaceSecrets(id: Long, pem: ByteArray, passphrase: ByteArray?): Int

    @Query("SELECT label FROM profiles WHERE keyId = :id ORDER BY label COLLATE NOCASE")
    suspend fun profilesUsing(id: Long): List<String>

    @Query("DELETE FROM ssh_keys WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
internal interface KnownHostDao {
    @Query("SELECT * FROM known_hosts WHERE host = :host AND port = :port")
    suspend fun find(host: String, port: Int): List<KnownHostEntity>

    @Query("SELECT * FROM known_hosts ORDER BY host, port, type")
    suspend fun all(): List<KnownHostEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: KnownHostEntity)

    @Query("DELETE FROM known_hosts WHERE host = :host AND port = :port")
    suspend fun delete(host: String, port: Int)
}

@Database(entities = [ProfileEntity::class, KeyEntity::class, KnownHostEntity::class], version = 1)
internal abstract class TerxDatabase : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun keys(): KeyDao
    abstract fun knownHosts(): KnownHostDao
}
