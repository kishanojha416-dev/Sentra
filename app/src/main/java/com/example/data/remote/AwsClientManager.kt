package com.example.data.remote

import com.example.BuildConfig
import com.example.data.local.SecureCredentialStore
import com.example.domain.CloudConnectionState
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Manages the configurable HTTPS Retrofit client for Amazon API Gateway.
 * - Reuses the shared OkHttpClient connection pool & thread pool via newBuilder()
 * - Only attaches redacted BASIC HTTP logging in debug builds (zero overhead in release)
 * - Coalesces health probes with a short TTL to avoid redundant startup/navigation traffic
 */
class AwsClientManager(
    private val credentialStore: SecureCredentialStore,
    private val baseOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    private val moshiInstance: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    private val apiOkHttpClient: OkHttpClient by lazy {
        val authInterceptor = Interceptor { chain ->
            val original = chain.request()
            val token = credentialStore.getCognitoIdToken()
            val builder = original.newBuilder()
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
            if (!token.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $token")
            }
            chain.proceed(builder.build())
        }

        baseOkHttpClient.newBuilder()
            .addInterceptor(authInterceptor)
            .apply {
                if (BuildConfig.DEBUG) {
                    val logger = HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                        redactHeader("Authorization")
                    }
                    addInterceptor(logger)
                }
            }
            .build()
    }

    @Volatile
    private var cachedBaseUrl: String = ""

    @Volatile
    private var cachedService: AwsApiService? = null

    @Volatile
    private var lastHealthUrl: String = ""

    @Volatile
    private var lastHealthHadToken: Boolean = false

    @Volatile
    private var lastHealthState: CloudConnectionState = CloudConnectionState.NOT_CONFIGURED

    @Volatile
    private var lastHealthCheckedMs: Long = 0L

    fun isValidHttpsBaseUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return try {
            val uri = URI(trimmed)
            !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun getApiService(baseUrl: String): AwsApiService? {
        val trimmed = baseUrl.trim()
        if (!isValidHttpsBaseUrl(trimmed)) return null
        val normalized = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        if (normalized == cachedBaseUrl && cachedService != null) {
            return cachedService
        }

        val retrofit = Retrofit.Builder()
            .baseUrl(normalized)
            .client(apiOkHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshiInstance))
            .build()

        val service = retrofit.create(AwsApiService::class.java)
        cachedBaseUrl = normalized
        cachedService = service
        return service
    }

    fun invalidateHealthCache() {
        lastHealthCheckedMs = 0L
    }

    suspend fun probeCloudHealth(
        baseUrl: String,
        forceRefresh: Boolean = false
    ): CloudConnectionState = withContext(Dispatchers.IO) {
        val trimmed = baseUrl.trim()
        if (trimmed.isBlank()) {
            lastHealthUrl = ""
            lastHealthHadToken = false
            lastHealthState = CloudConnectionState.NOT_CONFIGURED
            return@withContext CloudConnectionState.NOT_CONFIGURED
        }

        val hasToken = !credentialStore.getCognitoIdToken().isNullOrBlank()
        val now = System.currentTimeMillis()
        if (
            !forceRefresh &&
            trimmed == lastHealthUrl &&
            hasToken == lastHealthHadToken &&
            (now - lastHealthCheckedMs) < HEALTH_CACHE_TTL_MS
        ) {
            return@withContext lastHealthState
        }

        val service = getApiService(trimmed) ?: return@withContext CloudConnectionState.NOT_CONFIGURED
        val state = try {
            if (!hasToken) {
                // Distinguish network reachability from authenticated AWS access
                val healthResponse = service.getHealth()
                if (healthResponse.isSuccessful) {
                    CloudConnectionState.AUTH_REQUIRED
                } else {
                    CloudConnectionState.UNREACHABLE
                }
            } else {
                val response = service.getEmergencies()
                when {
                    response.isSuccessful -> CloudConnectionState.CONNECTED
                    response.code() == 401 || response.code() == 403 -> CloudConnectionState.AUTH_REQUIRED
                    else -> CloudConnectionState.UNREACHABLE
                }
            }
        } catch (_: Exception) {
            CloudConnectionState.UNREACHABLE
        }
        lastHealthUrl = trimmed
        lastHealthHadToken = hasToken
        lastHealthState = state
        lastHealthCheckedMs = System.currentTimeMillis()
        state
    }

    fun getMoshi(): Moshi = moshiInstance

    companion object {
        private const val HEALTH_CACHE_TTL_MS = 15_000L
    }
}
