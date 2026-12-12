package com.example.data.remote

import android.util.Base64
import com.example.domain.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class CognitoAuthResult {
    data class Success(
        val userId: String,
        val displayName: String,
        val role: UserRole,
        val campusZone: String,
        val idToken: String,
        val accessToken: String,
        val expiresAtMillis: Long
    ) : CognitoAuthResult()

    data class Failure(val reason: String) : CognitoAuthResult()
}

/**
 * Production Amazon Cognito InitiateAuth (USER_PASSWORD_AUTH) client over HTTPS.
 * Uses only public App Client ID configured in Settings; never embeds AWS secret keys.
 */
class CognitoAuthService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
) {

    suspend fun signIn(
        region: String,
        clientId: String,
        username: String,
        password: String
    ): CognitoAuthResult = withContext(Dispatchers.IO) {
        val cleanRegion = region.trim()
        val cleanClientId = clientId.trim()
        if (cleanRegion.isEmpty() || cleanClientId.isEmpty()) {
            return@withContext CognitoAuthResult.Failure(
                "AWS Cognito is not configured. Configure Region & App Client ID in Settings or use Prototype Demo Mode."
            )
        }
        if (!Regex("^[a-z]{2}-[a-z]+-\\d$").matches(cleanRegion)) {
            return@withContext CognitoAuthResult.Failure("Invalid AWS Cognito region format (e.g., ap-south-1).")
        }
        if (username.isBlank() || password.isBlank()) {
            return@withContext CognitoAuthResult.Failure("Username and password are required.")
        }

        val endpoint = "https://cognito-idp.$cleanRegion.amazonaws.com/"
        val payload = JSONObject().apply {
            put("AuthFlow", "USER_PASSWORD_AUTH")
            put("ClientId", cleanClientId)
            put("AuthParameters", JSONObject().apply {
                put("USERNAME", username.trim())
                put("PASSWORD", password)
            })
        }

        val request = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/x-amz-json-1.1")
            .header("X-Amz-Target", "AWSCognitoIdentityProviderService.InitiateAuth")
            .post(payload.toString().toRequestBody("application/x-amz-json-1.1".toMediaType()))
            .build()

        return@withContext try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errorMsg = try {
                        JSONObject(body).optString("message", "Cognito authentication failed (${response.code}).")
                    } catch (_: Exception) {
                        "Cognito authentication failed (HTTP ${response.code})."
                    }
                    return@withContext CognitoAuthResult.Failure(errorMsg)
                }

                val json = JSONObject(body)
                val authResult = json.optJSONObject("AuthenticationResult")
                    ?: return@withContext CognitoAuthResult.Failure("Cognito challenge required or missing tokens.")
                val idToken = authResult.optString("IdToken")
                val accessToken = authResult.optString("AccessToken")
                val expiresIn = authResult.optLong("ExpiresIn", 3600L)
                if (idToken.isBlank() || accessToken.isBlank()) {
                    return@withContext CognitoAuthResult.Failure("Cognito response did not contain valid tokens.")
                }

                val claims = decodeJwtPayload(idToken)
                val userId = claims.optString("sub", username.trim())
                val displayName = claims.optString("name", claims.optString("email", username.trim()))
                val zone = claims.optString("custom:campus_zone", "IIST Block A")
                val role = extractRoleFromClaims(claims)
                val expiresAt = System.currentTimeMillis() + (expiresIn * 1000L)

                CognitoAuthResult.Success(
                    userId = userId,
                    displayName = displayName,
                    role = role,
                    campusZone = zone,
                    idToken = idToken,
                    accessToken = accessToken,
                    expiresAtMillis = expiresAt
                )
            }
        } catch (e: Exception) {
            CognitoAuthResult.Failure("Unable to reach Amazon Cognito: ${e.localizedMessage ?: "Network error"}")
        }
    }

    private fun decodeJwtPayload(jwt: String): JSONObject {
        return try {
            val parts = jwt.split(".")
            if (parts.size < 2) return JSONObject()
            val decoded = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(decoded, Charsets.UTF_8))
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun extractRoleFromClaims(claims: JSONObject): UserRole {
        val groups = claims.optJSONArray("cognito:groups")
        if (groups != null) {
            for (i in 0 until groups.length()) {
                val g = groups.optString(i).uppercase()
                if (g.contains("ADMIN") || g.contains("OPERATOR")) return UserRole.ADMIN
                if (g.contains("FACULTY") || g.contains("STAFF")) return UserRole.FACULTY
            }
        }
        return when (claims.optString("custom:role", "").uppercase()) {
            "ADMIN", "OPERATOR" -> UserRole.ADMIN
            "FACULTY", "STAFF" -> UserRole.FACULTY
            else -> UserRole.STUDENT
        }
    }
}
