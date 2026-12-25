package com.sammykins.player.plex

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.UUID

internal val json = Json { ignoreUnknownKeys = true }

internal fun Request.Builder.deviceHeaders(id: String) =
    header("Accept", "application/json").header("X-Plex-Product", "Shelfskip").header("X-Plex-Client-Identifier", id)

class PlexHttpException internal constructor(
    val status: Int,
    internal val plexCode: Int? = null,
    val conflictingTitle: Boolean = false,
) : IOException("Plex returned HTTP $status")

class PlexSignInRequired : IOException("Link this device to Plex again")

internal val Int.rejectsCredential: Boolean get() = this == 401 || this == 498

internal fun OkHttpClient.read(request: Request): JsonElement = newCall(request).read()

internal fun Call.container(): JsonObject {
    val response = read() as? JsonObject
    return response?.get("MediaContainer") as? JsonObject ?: throw IOException("Missing Plex media container")
}

internal fun Call.read(): JsonElement =
    execute().use {
        if (!it.isSuccessful) {
            // A missing device key and a malformed signature both return 422.
            val plexCode =
                if (it.code == 422 && request().url.encodedPath == "/api/v2/auth/token") {
                    val error = it.peekBody(4096).string()
                    runCatching {
                        json
                            .parseToJsonElement(error)
                            .jsonObject["errors"]
                            ?.jsonArray
                            ?.singleOrNull()
                            ?.jsonObject
                            ?.get("code")
                            ?.jsonPrimitive
                            ?.intOrNull
                    }.getOrNull()
                } else {
                    null
                }
            throw PlexHttpException(it.code, plexCode)
        }
        try {
            json.parseToJsonElement(it.body.string())
        } catch (_: kotlinx.serialization.SerializationException) {
            throw IOException("Malformed Plex response")
        }
    }

private fun ByteArray.base64() = Base64.getUrlEncoder().withoutPadding().encodeToString(this)

private fun BigInteger.unsigned() =
    toByteArray()
        .let {
            if (it.first() ==
                0.toByte()
            ) {
                it.copyOfRange(1, it.size)
            } else {
                it
            }
        }.base64()

data class LinkCode(
    val id: Long,
    val code: String,
    val expiresAt: Instant,
) {
    val link: HttpUrl get() = "https://plex.tv/link/".toHttpUrl().newBuilder().addQueryParameter("pin", code).build()
}

/** Blocking calls. Reuse the installation's identifier and signing key across launches. */
class PlexDevice(
    val identifier: String,
    private val keys: KeyPair,
) {
    constructor() : this(
        UUID.randomUUID().toString(),
        KeyPairGenerator
            .getInstance("RSA")
            .apply {
                initialize(2048)
            }.generateKeyPair(),
    )

    internal val http = OkHttpClient.Builder().followRedirects(false).build()
    private val api = "https://clients.plex.tv/api/v2/".toHttpUrl()
    private var needsLink = false

    internal fun call(
        path: String,
        body: JsonObject? = null,
        token: String? = null,
        query: Pair<String, String>? = null,
    ): JsonElement {
        val url =
            requireNotNull(api.resolve(path))
                .newBuilder()
                .apply {
                    query?.let { addQueryParameter(it.first, it.second) }
                }.build()
        val request = Request.Builder().url(url).deviceHeaders(identifier)
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        if (token != null) request.header("X-Plex-Token", token)
        return http.read(request.build())
    }

    fun beginLink(): LinkCode {
        val key = keys.public as RSAPublicKey
        val body =
            buildJsonObject {
                put("strong", false)
                put(
                    "jwk",
                    buildJsonObject {
                        put("kid", identifier)
                        put("alg", "RS256")
                        put("kty", "RSA")
                        put("e", key.publicExponent.unsigned())
                        put("n", key.modulus.unsigned())
                    },
                )
            }
        val pin = call("pins", body).jsonObject
        return LinkCode(
            pin
                .getValue("id")
                .jsonPrimitive.content
                .toLong(),
            pin.getValue("code").jsonPrimitive.content,
            Instant.parse(pin.getValue("expiresAt").jsonPrimitive.content),
        )
    }

    @Synchronized
    fun poll(link: LinkCode): PlexAccount? =
        call(
            "pins/${link.id}",
            query = "deviceJWT" to signedJwt(null),
        ).jsonObject["authToken"]?.jsonPrimitive?.contentOrNull?.let {
            account(it).also { needsLink = false }
        }

    fun refresh(): PlexAccount = account(refreshToken())

    @Synchronized
    internal fun refreshToken(): String {
        if (needsLink) throw PlexSignInRequired()
        return try {
            val nonce =
                call("auth/nonce")
                    .jsonObject
                    .getValue("nonce")
                    .jsonPrimitive.content
            call(
                "auth/token",
                buildJsonObject {
                    put("jwt", signedJwt(nonce))
                },
            ).jsonObject.getValue("auth_token").jsonPrimitive.content.also(::requireDeviceToken)
        } catch (error: PlexHttpException) {
            if (error.status == 401 || error.status == 403 || error.plexCode == 1097) {
                needsLink = true
                throw PlexSignInRequired()
            }
            throw error
        }
    }

    private fun account(token: String): PlexAccount {
        requireDeviceToken(token)
        return PlexAccount(this, token)
    }

    private fun requireDeviceToken(token: String) {
        check(token.count { it == '.' } == 2) { "Plex did not issue a refreshable device token" }
    }

    private fun signedJwt(nonce: String?): String {
        val header =
            buildJsonObject {
                put("alg", "RS256")
                put("typ", "JWT")
                put("kid", identifier)
            }
        val payload =
            buildJsonObject {
                put("aud", "plex.tv")
                put("iss", identifier)
                val now = Instant.now().epochSecond
                put("iat", now)
                put("exp", now + 300)
                nonce?.let {
                    put("nonce", JsonPrimitive(it))
                    put("scope", "username")
                }
            }
        val data = header.toString().toByteArray().base64() + "." + payload.toString().toByteArray().base64()
        val signature =
            Signature
                .getInstance("SHA256withRSA")
                .apply {
                    initSign(keys.private)
                    update(data.toByteArray())
                }.sign()
        return "$data.${signature.base64()}"
    }
}
