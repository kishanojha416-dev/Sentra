package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DeliveryLogEntity
import com.example.data.local.EmergencyEntity
import com.example.data.local.PendingSyncEntity
import com.example.data.local.SentraDatabase
import com.example.domain.DeliveryChannel
import com.example.domain.DeliveryStatus
import com.example.domain.EmergencyStatus
import com.example.domain.OperatingMode
import com.example.domain.SyncStatus
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SentraDatabaseRobolectricTest {

    private lateinit var db: SentraDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, SentraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `duplicate emergency ID insertion is ignored to prevent duplicate alerts`() = runTest {
        val emergency = EmergencyEntity(
            emergencyId = "SNT1001A",
            emergencyType = "FIRE",
            severity = "CRITICAL",
            instructions = "Evacuate Block A.",
            createdAt = 1735000000000L,
            createdBy = "Demo Admin",
            status = EmergencyStatus.ACTIVE.name,
            targetZones = "Block A",
            deliveryMode = OperatingMode.OFFLINE_CELLULAR_SMS.name
        )

        val firstRow = db.emergencyDao().insertEmergencyIfAbsent(emergency)
        val duplicateRow = db.emergencyDao().insertEmergencyIfAbsent(emergency.copy(instructions = "Duplicate"))

        assertTrue(firstRow > 0L)
        assertEquals(-1L, duplicateRow)
        assertEquals("Evacuate Block A.", db.emergencyDao().getEmergencyById("SNT1001A")?.instructions)
    }

    @Test
    fun `delivery log transitions accurately from SENDING to SMS_SENT to DELIVERY_UNCONFIRMED`() = runTest {
        val log = DeliveryLogEntity(
            logId = "sms_SNT1001A_r1",
            emergencyId = "SNT1001A",
            recipientId = "r1",
            recipientName = "Test Student 1",
            channel = DeliveryChannel.SIM_SMS.name,
            status = DeliveryStatus.SENDING.name,
            attemptedAt = 1000L
        )
        db.deliveryLogDao().upsertLog(log)
        db.deliveryLogDao().updateLogStatus(log.logId, DeliveryStatus.SMS_SENT.name, sentAt = 2000L)
        db.deliveryLogDao().updateLogStatus(
            log.logId,
            DeliveryStatus.DELIVERY_UNCONFIRMED.name,
            failureReason = "Carrier delivery receipt not received"
        )

        val saved = db.deliveryLogDao().getLogById(log.logId)
        assertNotNull(saved)
        assertEquals(DeliveryStatus.DELIVERY_UNCONFIRMED.name, saved?.status)
        assertEquals(2000L, saved?.sentAt)
    }

    @Test
    fun `pending sync queue deduplicates by deterministic operationId`() = runTest {
        val op = PendingSyncEntity(
            operationId = "CREATE_EMERGENCY_SNT1001A",
            operationType = "CREATE_EMERGENCY",
            entityId = "SNT1001A",
            payload = """{"emergencyId":"SNT1001A"}""",
            syncStatus = SyncStatus.PENDING.name
        )
        db.pendingSyncDao().upsertOperation(op)
        db.pendingSyncDao().upsertOperation(op)

        val unsynced = db.pendingSyncDao().getUnsyncedOperations()
        assertEquals(1, unsynced.size)
    }

    private fun assertTrue(condition: Boolean) {
        org.junit.Assert.assertTrue(condition)
    }
}
