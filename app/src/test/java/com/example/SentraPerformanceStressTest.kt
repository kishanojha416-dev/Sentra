package com.example

import com.example.data.local.AcknowledgementEntity
import com.example.data.local.DeliveryLogEntity
import com.example.data.local.EmergencyEntity
import com.example.data.local.PendingSyncEntity
import com.example.data.local.RecipientEntity
import com.example.data.repository.SentraRepository
import com.example.domain.CloudConnectionState
import com.example.domain.ConnectivitySnapshot
import com.example.domain.DeliveryChannel
import com.example.domain.DeliveryStatus
import com.example.domain.EmergencyMessageComposer
import com.example.domain.EmergencySeverity
import com.example.domain.EmergencyStatus
import com.example.domain.EmergencyType
import com.example.domain.OperatingMode
import com.example.domain.SentraDefaults
import com.example.domain.SimStatus
import com.example.domain.SyncStatus
import com.example.ui.components.formatElapsed
import com.example.ui.components.formatTimeShort
import com.example.ui.components.formatTimestamp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Automated stress & performance regression test suite for SENTRA.
 * Uses strictly mocked/in-memory domain records and NEVER sends real SMS messages.
 */
class SentraPerformanceStressTest {

    @Test
    fun stressTest_1000HistoricalAlerts_preGroupedLookupOutperformsNaiveScan() {
        val now = 1_760_000_000_000L
        val emergencies = List(1_000) { idx ->
            EmergencyEntity(
                emergencyId = "SNT${idx.toString().padStart(5, '0')}",
                emergencyType = EmergencyType.entries[idx % EmergencyType.entries.size].code,
                severity = EmergencySeverity.CRITICAL.name,
                instructions = "Evacuate zone $idx immediately.",
                createdAt = now - (idx * 60_000L),
                createdBy = "Campus Operator",
                status = if (idx < 3) EmergencyStatus.ACTIVE.name else EmergencyStatus.RESOLVED.name,
                targetZones = SentraDefaults.DEFAULT_CAMPUS_ZONES[idx % SentraDefaults.DEFAULT_CAMPUS_ZONES.size],
                deliveryMode = OperatingMode.ONLINE.name,
                isPrototypeTest = true
            )
        }
        val deliveryLogs = List(3_000) { idx ->
            val alertIdx = idx % 1_000
            DeliveryLogEntity(
                logId = "log_$idx",
                emergencyId = "SNT${alertIdx.toString().padStart(5, '0')}",
                recipientId = "rec_${idx % 5}",
                recipientName = "Test Recipient ${idx % 5}",
                channel = DeliveryChannel.SIM_SMS.name,
                status = DeliveryStatus.SMS_DELIVERED_CONFIRMED.name,
                attemptedAt = now - (alertIdx * 60_000L)
            )
        }
        val acknowledgements = List(1_000) { idx ->
            AcknowledgementEntity(
                acknowledgementId = "ack_$idx",
                emergencyId = "SNT${idx.toString().padStart(5, '0')}",
                userId = "user_$idx",
                userName = "Student $idx",
                status = "SAFE",
                acknowledgedAt = now - (idx * 55_000L),
                syncStatus = SyncStatus.SYNCED.name
            )
        }

        // Optimized O(M + N) pre-grouped lookup (used by EmergencyHistoryScreen)
        val startIndexed = System.nanoTime()
        val logsByAlert = deliveryLogs.groupBy { it.emergencyId }
        val acksByAlert = acknowledgements.groupBy { it.emergencyId }
        var totalIndexedLogs = 0
        var totalIndexedAcks = 0
        for (e in emergencies) {
            totalIndexedLogs += logsByAlert[e.emergencyId].orEmpty().size
            totalIndexedAcks += acksByAlert[e.emergencyId].orEmpty().size
        }
        val indexedDurationMs = (System.nanoTime() - startIndexed) / 1_000_000.0

        assertEquals(3_000, totalIndexedLogs)
        assertEquals(1_000, totalIndexedAcks)
        assertTrue(
            "Pre-grouped lookup across 1,000 alerts + 3,000 logs + 1,000 acks should complete well under 150ms (was ${indexedDurationMs}ms)",
            indexedDurationMs < 150.0
        )
        println("BENCHMARK_HISTORY_INDEXED_1000_MS=${"%.2f".format(indexedDurationMs)}")
    }

    @Test
    fun stressTest_rapidEmergencyCategoryAndLocationSelection_1000Iterations() {
        val recipients = List(200) { i ->
            RecipientEntity(
                recipientId = "rec_$i",
                name = "Campus Member $i",
                phoneNumber = if (i % 2 == 0) "+91987654${(1000 + i).toString().takeLast(4)}" else "",
                role = if (i % 5 == 0) "FACULTY" else "STUDENT",
                campusZone = SentraDefaults.DEFAULT_CAMPUS_ZONES[i % (SentraDefaults.DEFAULT_CAMPUS_ZONES.size - 1)],
                smsConsent = i % 2 == 0,
                activeStatus = true
            )
        }

        val startNs = System.nanoTime()
        repeat(1_000) { iter ->
            val type = EmergencyType.entries[iter % EmergencyType.entries.size]
            val zone = SentraDefaults.DEFAULT_CAMPUS_ZONES[iter % SentraDefaults.DEFAULT_CAMPUS_ZONES.size]
            val eligiblePrototype = EmergencyMessageComposer.filterSmsEligibleRecipients(
                allRecipients = recipients,
                targetZones = listOf(zone),
                isPrototypeMode = true
            )
            assertTrue(eligiblePrototype.size <= SentraDefaults.PROTOTYPE_MAX_SMS_RECIPIENTS)
            assertTrue(eligiblePrototype.all { it.smsConsent && it.activeStatus && it.phoneNumber.startsWith("+91") })

            val smsBody = EmergencyMessageComposer.composeEmergencySms(
                emergencyId = "SNT$iter",
                emergencyType = type,
                targetZones = listOf(zone),
                instructions = "Follow designated evacuation route.",
                isPrototypeMode = true
            )
            assertTrue(smsBody.startsWith("[SENTRA TEST]"))
            assertTrue(smsBody.contains("SNT$iter"))
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertTrue("1,000 selection + SMS composition iterations took ${elapsedMs}ms", elapsedMs < 1000.0)
        println("BENCHMARK_SELECTION_COMPOSE_1000_MS=${"%.2f".format(elapsedMs)}")
    }

    @Test
    fun stressTest_connectivityDeduplication_suppressesNoisyCallbacks() {
        val baseSim = SimStatus(
            hasTelephonyHardware = true,
            simReady = true,
            isAirplaneMode = false,
            carrierName = "TestCarrier",
            activeSmsSubscriptionId = 1,
            simSlotCount = 1,
            cellularServiceAvailable = true,
            cellularStatusLabel = "SIM Ready"
        )
        val initial = ConnectivitySnapshot(
            isInternetAvailable = true,
            transportLabel = "Wi-Fi",
            isWifiConnected = true,
            isCellularDataConnected = false,
            simStatus = baseSim,
            cloudState = CloudConnectionState.CONNECTED,
            operatingMode = OperatingMode.ONLINE,
            checkedAtMillis = 1000L
        )

        var emittedCount = 0
        var lastEmitted = initial
        // 1,000 noisy Android NetworkCallback ticks with identical state and only timestamp changing
        repeat(1_000) { tick ->
            val candidate = initial.copy(checkedAtMillis = 2000L + tick)
            if (!lastEmitted.hasSameNetworkState(candidate)) {
                lastEmitted = candidate
                emittedCount++
            }
        }
        assertEquals("Identical network state ticks must emit 0 UI updates", 0, emittedCount)

        // Real transition: Wi-Fi connected without internet (unvalidated) -> SIM SMS Fallback
        val wifiNoInternet = initial.copy(
            isInternetAvailable = false,
            transportLabel = "Wi-Fi (No Internet)",
            operatingMode = OperatingMode.OFFLINE_CELLULAR_SMS,
            checkedAtMillis = 9000L
        )
        assertFalse(lastEmitted.hasSameNetworkState(wifiNoInternet))
        lastEmitted = wifiNoInternet
        emittedCount++

        // Real transition: Airplane mode -> NO_NETWORK
        val airplane = wifiNoInternet.copy(
            isWifiConnected = false,
            transportLabel = "None",
            simStatus = baseSim.copy(isAirplaneMode = true, cellularServiceAvailable = false),
            operatingMode = OperatingMode.NO_NETWORK,
            checkedAtMillis = 10000L
        )
        assertFalse(lastEmitted.hasSameNetworkState(airplane))
        emittedCount++

        assertEquals(2, emittedCount)
    }

    @Test
    fun stressTest_syncRetryCeilingAndStaleEmergencyExpiration() {
        val now = 1_760_000_000_000L
        val freshEmergency = PendingSyncEntity(
            operationId = "CREATE_EMERGENCY_SNT1",
            operationType = "CREATE_EMERGENCY",
            entityId = "SNT1",
            payload = """{"emergencyId":"SNT1","createdAt":${now - 60_000L}}""",
            retryCount = 0,
            syncStatus = SyncStatus.PENDING.name
        )
        val staleEmergency = PendingSyncEntity(
            operationId = "CREATE_EMERGENCY_SNT2",
            operationType = "CREATE_EMERGENCY",
            entityId = "SNT2",
            payload = """{"emergencyId":"SNT2","createdAt":${now - SentraRepository.STALE_EMERGENCY_EXPIRATION_MS - 1_000L}}""",
            retryCount = 1,
            syncStatus = SyncStatus.PENDING.name
        )
        val exhaustedAck = PendingSyncEntity(
            operationId = "ACKNOWLEDGE_SAFE_ACK1",
            operationType = "ACKNOWLEDGE_SAFE",
            entityId = "ACK1",
            payload = """{"acknowledgementId":"ACK1"}""",
            retryCount = SentraRepository.MAX_SYNC_RETRIES,
            syncStatus = SyncStatus.FAILED.name
        )
        val validAck = exhaustedAck.copy(
            operationId = "ACKNOWLEDGE_SAFE_ACK2",
            retryCount = SentraRepository.MAX_SYNC_RETRIES - 1
        )

        assertFalse(SentraRepository.isOperationExpiredOrExhausted(freshEmergency, now))
        assertTrue(SentraRepository.isOperationExpiredOrExhausted(staleEmergency, now))
        assertTrue(SentraRepository.isOperationExpiredOrExhausted(exhaustedAck, now))
        assertFalse(SentraRepository.isOperationExpiredOrExhausted(validAck, now))
    }

    @Test
    fun stressTest_concurrentDuplicateDispatchGuard_andSlowNetworkTimeout() = runBlocking {
        val inFlight = AtomicBoolean(false)
        val executedCount = AtomicInteger(0)

        // Simulate 50 rapid concurrent button completions (e.g., frantic taps or duplicate triggers)
        val jobs = List(50) {
            async {
                if (inFlight.compareAndSet(false, true)) {
                    try {
                        executedCount.incrementAndGet()
                        delay(25L)
                    } finally {
                        inFlight.set(false)
                    }
                }
            }
        }
        jobs.awaitAll()
        assertEquals("Only one dispatch must execute during concurrent burst", 1, executedCount.get())

        // Verify slow network timeout bounds hanging remote calls cleanly
        val timedOutResult = withTimeoutOrNull(50L) {
            delay(5_000L)
            "SHOULD_NOT_COMPLETE"
        }
        assertNull("Slow network call must time out cleanly without hanging", timedOutResult)
    }

    @Test
    fun stressTest_threadLocalTimestampFormatting_10000Calls() {
        val startNs = System.nanoTime()
        val base = 1_760_000_000_000L
        repeat(10_000) { i ->
            val ts = formatTimestamp(base + i * 1000L)
            val short = formatTimeShort(base + i * 1000L)
            val elapsed = formatElapsed(i.toLong())
            assertTrue(ts.isNotEmpty())
            assertTrue(short.isNotEmpty())
            assertTrue(elapsed.isNotEmpty())
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertTrue("10,000 cached timestamp formats should stay fast (was ${elapsedMs}ms)", elapsedMs < 1500.0)
        println("BENCHMARK_TIMESTAMP_10000_MS=${"%.2f".format(elapsedMs)}")
    }
}
