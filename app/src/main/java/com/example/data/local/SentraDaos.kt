package com.example.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface UserDao {
    @Query("SELECT * FROM users")
    fun observeUsers(): Flow<List<UserEntity>>

    @Query("SELECT * FROM users WHERE userId = :userId LIMIT 1")
    suspend fun getUserById(userId: String): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUser(user: UserEntity)

    @Query("UPDATE users SET fcmToken = :token WHERE userId = :userId")
    suspend fun updateFcmToken(userId: String, token: String)
}

@Dao
interface RecipientDao {
    @Query("SELECT * FROM recipients ORDER BY campusZone ASC, name ASC")
    fun observeAllRecipients(): Flow<List<RecipientEntity>>

    @Query("SELECT * FROM recipients ORDER BY campusZone ASC, name ASC")
    suspend fun getAllRecipientsOnce(): List<RecipientEntity>

    @Query("SELECT * FROM recipients WHERE recipientId = :id LIMIT 1")
    suspend fun getRecipientById(id: String): RecipientEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecipient(recipient: RecipientEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRecipientsIfAbsent(recipients: List<RecipientEntity>)

    @Update
    suspend fun updateRecipient(recipient: RecipientEntity)

    @Delete
    suspend fun deleteRecipient(recipient: RecipientEntity)

    @Query("DELETE FROM recipients")
    suspend fun deleteAllRecipients()
}

@Dao
interface EmergencyDao {
    @Query("SELECT * FROM emergencies ORDER BY createdAt DESC")
    fun observeAllEmergencies(): Flow<List<EmergencyEntity>>

    @Query("SELECT * FROM emergencies ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecentEmergencies(limit: Int): Flow<List<EmergencyEntity>>

    @Query("SELECT COUNT(*) FROM emergencies")
    fun observeTotalEmergencyCount(): Flow<Int>

    @Query("SELECT * FROM emergencies WHERE status != 'RESOLVED' ORDER BY createdAt DESC")
    fun observeActiveEmergencies(): Flow<List<EmergencyEntity>>

    @Query("SELECT * FROM emergencies WHERE emergencyId = :id LIMIT 1")
    fun observeEmergencyById(id: String): Flow<EmergencyEntity?>

    @Query("SELECT * FROM emergencies WHERE emergencyId = :id LIMIT 1")
    suspend fun getEmergencyById(id: String): EmergencyEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEmergencyIfAbsent(emergency: EmergencyEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEmergency(emergency: EmergencyEntity)

    @Query("UPDATE emergencies SET status = :status, resolvedAt = :resolvedAt WHERE emergencyId = :emergencyId")
    suspend fun updateStatus(emergencyId: String, status: String, resolvedAt: Long? = null)

    @Query("DELETE FROM emergencies")
    suspend fun deleteAllEmergencies()
}

@Dao
interface DeliveryLogDao {
    @Query("SELECT * FROM delivery_logs ORDER BY attemptedAt DESC")
    fun observeAllLogs(): Flow<List<DeliveryLogEntity>>

    @Query("SELECT * FROM delivery_logs WHERE emergencyId = :emergencyId ORDER BY attemptedAt DESC")
    fun observeLogsForEmergency(emergencyId: String): Flow<List<DeliveryLogEntity>>

    @Query("SELECT * FROM delivery_logs WHERE emergencyId = :emergencyId")
    suspend fun getLogsForEmergencyOnce(emergencyId: String): List<DeliveryLogEntity>

    @Query("SELECT * FROM delivery_logs WHERE emergencyId = :emergencyId AND recipientId = :recipientId AND channel = :channel LIMIT 1")
    suspend fun findExistingLog(emergencyId: String, recipientId: String, channel: String): DeliveryLogEntity?

    @Query("SELECT * FROM delivery_logs WHERE logId = :logId LIMIT 1")
    suspend fun getLogById(logId: String): DeliveryLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLog(log: DeliveryLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLogs(logs: List<DeliveryLogEntity>)

    @Query(
        "UPDATE delivery_logs SET status = :status, sentAt = COALESCE(:sentAt, sentAt), " +
            "deliveredAt = COALESCE(:deliveredAt, deliveredAt), failureReason = :failureReason " +
            "WHERE logId = :logId"
    )
    suspend fun updateLogStatus(
        logId: String,
        status: String,
        sentAt: Long? = null,
        deliveredAt: Long? = null,
        failureReason: String? = null
    )

    @Query("DELETE FROM delivery_logs")
    suspend fun deleteAllLogs()
}

@Dao
interface AcknowledgementDao {
    @Query("SELECT * FROM acknowledgements ORDER BY acknowledgedAt DESC")
    fun observeAllAcknowledgements(): Flow<List<AcknowledgementEntity>>

    @Query("SELECT * FROM acknowledgements WHERE emergencyId = :emergencyId ORDER BY acknowledgedAt DESC")
    fun observeAcknowledgementsForEmergency(emergencyId: String): Flow<List<AcknowledgementEntity>>

    @Query("SELECT * FROM acknowledgements WHERE emergencyId = :emergencyId")
    suspend fun getAcknowledgementsForEmergencyOnce(emergencyId: String): List<AcknowledgementEntity>

    @Query("SELECT * FROM acknowledgements WHERE emergencyId = :emergencyId AND userId = :userId LIMIT 1")
    suspend fun getAcknowledgement(emergencyId: String, userId: String): AcknowledgementEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAcknowledgement(ack: AcknowledgementEntity)

    @Query("UPDATE acknowledgements SET syncStatus = :syncStatus WHERE acknowledgementId = :ackId")
    suspend fun updateSyncStatus(ackId: String, syncStatus: String)

    @Query("DELETE FROM acknowledgements")
    suspend fun deleteAllAcknowledgements()
}

@Dao
interface PendingSyncDao {
    @Query("SELECT * FROM pending_sync ORDER BY lastAttempt ASC")
    fun observePendingSync(): Flow<List<PendingSyncEntity>>

    @Query("SELECT * FROM pending_sync WHERE syncStatus != 'SYNCED' ORDER BY operationId ASC")
    suspend fun getUnsyncedOperations(): List<PendingSyncEntity>

    @Query("SELECT COUNT(*) FROM pending_sync WHERE syncStatus != 'SYNCED'")
    fun observeUnsyncedCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOperation(operation: PendingSyncEntity)

    @Query("UPDATE pending_sync SET syncStatus = :status, retryCount = :retryCount, lastAttempt = :lastAttempt WHERE operationId = :operationId")
    suspend fun updateSyncAttempt(operationId: String, status: String, retryCount: Int, lastAttempt: Long)

    @Query("DELETE FROM pending_sync WHERE syncStatus = 'SYNCED' AND lastAttempt IS NOT NULL AND lastAttempt < :cutoffMillis")
    suspend fun deleteStaleSyncedOperations(cutoffMillis: Long)

    @Query("DELETE FROM pending_sync WHERE operationId = :operationId")
    suspend fun deleteOperation(operationId: String)

    @Query("DELETE FROM pending_sync")
    suspend fun deleteAllPendingSync()
}

@Dao
interface EmergencyTemplateDao {
    @Query("SELECT * FROM emergency_templates ORDER BY emergencyType ASC, language ASC")
    fun observeAllTemplates(): Flow<List<EmergencyTemplateEntity>>

    @Query("SELECT * FROM emergency_templates WHERE emergencyType = :type AND language = :language LIMIT 1")
    suspend fun getTemplate(type: String, language: String): EmergencyTemplateEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTemplatesIfAbsent(templates: List<EmergencyTemplateEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTemplates(templates: List<EmergencyTemplateEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTemplate(template: EmergencyTemplateEntity)
}
