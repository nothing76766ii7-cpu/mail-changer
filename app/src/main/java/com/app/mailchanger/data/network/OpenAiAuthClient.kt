package com.app.mailchanger.data.network

import android.util.Base64
import com.app.mailchanger.data.model.ResultStatus
import com.app.mailchanger.data.totp.TotpEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class TransientHttpException(val httpCode: Int, message: String) : IOException(message)

internal fun Response.throwIfTransient(): Response {
    if (code == 429 || code in 500..599) {
        val snippet = runCatching { body?.string()?.take(200) ?: "" }.getOrDefault("")
        close()
        throw TransientHttpException(code, "HTTP $code $snippet")
    }
    return this
}

class SessionCookieJar(private val storageDir: File, sessionKey: String) : CookieJar {
    private val file = File(storageDir, "$sessionKey.json")
    private val cookies = ConcurrentHashMap<String, Cookie>()

    init { load() }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        return cookies.values.filter { it.expiresAt > now && it.matches(url) }
    }

    override fun saveFromResponse(url: HttpUrl, responseCookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        responseCookies.forEach { cookie ->
            val key = "${cookie.name}|${cookie.domain}|${cookie.path}"
            if (cookie.expiresAt in 1..now) cookies.remove(key) else cookies[key] = cookie
        }
        persist()
    }

    private fun persist() {
        runCatching {
            storageDir.mkdirs()
            val array = org.json.JSONArray()
            cookies.values.forEach { c ->
                array.put(JSONObject().apply {
                    put("name", c.name); put("value", c.value)
                    put("domain", c.domain); put("path", c.path)
                    put("expiresAt", c.expiresAt); put("secure", c.secure)
                    put("httpOnly", c.httpOnly); put("hostOnly", c.hostOnly)
                })
            }
            file.writeText(array.toString())
        }
    }

    private fun load() {
        runCatching {
            if (!file.exists()) return
            val array = org.json.JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val builder = Cookie.Builder()
                    .name(o.getString("name"))
                    .value(o.getString("value"))
                if (o.optBoolean("hostOnly")) builder.hostOnlyDomain(o.getString("domain"))
                else builder.domain(o.getString("domain"))
                builder.path(o.getString("path"))
                if (o.optBoolean("secure")) builder.secure()
                if (o.optBoolean("httpOnly")) builder.httpOnly()
                val expires = o.optLong("expiresAt", Long.MAX_VALUE)
                if (expires in 1 until Long.MAX_VALUE) builder.expiresAt(expires)
                runCatching {
                    cookies["${o.getString("name")}|${o.getString("domain")}|${o.getString("path")}"] = builder.build()
                }
            }
        }
    }
}

object HttpClientFactory {
    private val USER_AGENTS = listOf(
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        "Mozilla/5.0 (X11; Linux x86_64; rv:125.0) Gecko/20100101 Firefox/125.0",
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36"
    )
    private val clientCache = ConcurrentHashMap<String, OkHttpClient>()

    fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun isValidProxy(spec: String): Boolean = runCatching { parseProxy(spec) }.isSuccess

    fun build(proxySpec: String?, sessionDir: File, email: String): OkHttpClient {
        val proxyKey = proxySpec?.trim()?.takeIf { it.isNotEmpty() } ?: "direct"
        return clientCache.computeIfAbsent("$proxyKey|${sha256Hex(email)}") {
            val builder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false)
                .cookieJar(SessionCookieJar(sessionDir, sha256Hex(email)))
                .addInterceptor { chain ->
                    val uaIndex = (email.hashCode().mod(USER_AGENTS.size) + USER_AGENTS.size).mod(USER_AGENTS.size)
                    chain.proceed(
                        chain.request().newBuilder()
                            .header("User-Agent", USER_AGENTS[uaIndex])
                            .header("Accept", "application/json, text/html, */*")
                            .build()
                    )
                }
            val parsed = runCatching { parseProxy(proxySpec) }.getOrNull()
            if (parsed != null) {
                val (proxy, auth) = parsed
                builder.proxy(proxy)
                if (auth != null) {
                    val (user, pass) = auth
                    builder.proxyAuthenticator { _, response ->
                        if (response.code == 407)
                            response.request.newBuilder()
                                .header("Proxy-Authorization", okhttp3.Credentials.basic(user, pass))
                                .build()
                        else null
                    }
                }
            }
            builder.build()
        }
    }

    private fun parseProxy(spec: String?): Pair<Proxy, Pair<String, String>?>? {
        val raw = spec?.trim().orEmpty()
        if (raw.isEmpty()) return null
        var rest = raw
        var type = Proxy.Type.SOCKS
        for (prefix in listOf(
            "socks5://" to Proxy.Type.SOCKS, "socks4://" to Proxy.Type.SOCKS,
            "http://" to Proxy.Type.HTTP, "https://" to Proxy.Type.HTTP
        )) {
            if (rest.startsWith(prefix.first)) { rest = rest.removePrefix(prefix.first); type = prefix.second; break }
        }
        var auth: Pair<String, String>? = null
        if ('@' in rest) {
            val at = rest.lastIndexOf('@')
            val userinfo = rest.substring(0, at)
            rest = rest.substring(at + 1)
            val colon = userinfo.indexOf(':')
            require(colon > 0)
            auth = userinfo.substring(0, colon) to userinfo.substring(colon + 1)
        }
        val parts = rest.split(":")
        require(parts.size == 2 && parts[0].isNotEmpty())
        val port = parts[1].toIntOrNull()
        require(port != null && port in 1..65535)
        return Proxy(type, InetSocketAddress.createUnresolved(parts[0], port)) to auth
    }
}

data class AuthSession(
    val email: String,
    val password: String,
    val accessToken: String,
    val client: OkHttpClient
)

sealed class AuthResult {
    data class Success(val session: AuthSession) : AuthResult()
    data class Failure(val status: ResultStatus, val reason: String) : AuthResult()
}

class OpenAiAuthClient(private val client: OkHttpClient) {

    companion object {
        // FIX: correct base is auth0.openai.com, not auth.openai.com
        private const val AUTH_BASE = "https://auth0.openai.com"
        private const val CLIENT_ID = "pdlLIX2Y72MIl2rhLhTE9VV9bN905kBh"
        private const val REDIRECT_URI = "com.openai.chat://auth0.openai.com/ios/com.openai.chat/callback"
        private const val AUDIENCE = "https://api.openai.com/v1"
        private const val SCOPE = "openid profile email offline_access"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        // FIX: Auth0-Client header — base64 of client metadata JSON (required, 405 without it)
        private val AUTH0_CLIENT: String by lazy {
            val meta = JSONObject().apply {
                put("name", "okhttp")
                put("version", "4.12.0")
                put("env", JSONObject().apply { put("android", android.os.Build.VERSION.RELEASE) })
            }.toString()
            Base64.encodeToString(meta.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
        }

        private fun randomToken(): String =
            (1..32).map { "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_".random() }.joinToString("")

        private fun extractState(html: String): String? =
            Regex("""name="state"\s+value="([^"]+)"""").find(html)?.groupValues?.get(1)
                ?: Regex(""""state":"([^"]+)"""").find(html)?.groupValues?.get(1)

        private fun extractCode(text: String): String? =
            Regex("""[?&]code=([^&\s"']+)""").find(text)?.groupValues?.get(1)

        private fun isMfaChallenge(body: String): Boolean {
            val lower = body.lowercase()
            return "mfa" in lower || "authenticator" in lower || "one-time" in lower || "otp" in lower
        }
    }

    suspend fun login(email: String, password: String, totpSecret: String?): AuthResult =
        withContext(Dispatchers.IO) {
            try {
                // Step 1 — /authorize: get state + cookies
                val stateSeed = randomToken()
                val authorizeUrl = "$AUTH_BASE/authorize".toHttpUrl().newBuilder()
                    .addQueryParameter("response_type", "code")
                    .addQueryParameter("client_id", CLIENT_ID)
                    .addQueryParameter("redirect_uri", REDIRECT_URI)
                    .addQueryParameter("scope", SCOPE)
                    .addQueryParameter("audience", AUDIENCE)
                    .addQueryParameter("state", stateSeed)
                    .addQueryParameter("nonce", randomToken())
                    .addQueryParameter("code_challenge_method", "S256")
                    .addQueryParameter("code_challenge", randomToken())
                    .build()

                var response = client.newCall(
                    Request.Builder()
                        .url(authorizeUrl)
                        .header("Auth0-Client", AUTH0_CLIENT)
                        .build()
                ).execute()
                response = followToPage(response)
                val startBody = response.body?.string().orEmpty()
                var state = extractState(startBody) ?: stateSeed

                // Step 2 — identifier: JSON body + Auth0-Client header (FIX: was FormBody, wrong host)
                val identifierJson = JSONObject().apply {
                    put("client_id", CLIENT_ID)
                    put("redirect_uri", REDIRECT_URI)
                    put("response_type", "code")
                    put("scope", SCOPE)
                    put("audience", AUDIENCE)
                    put("state", state)
                    put("nonce", randomToken())
                    put("connection", "Username-Password-Authentication")
                    put("username", email)
                }.toString().toRequestBody(JSON_MEDIA)

                response = client.newCall(
                    Request.Builder()
                        .url("$AUTH_BASE/u/login/identifier")
                        .post(identifierJson)
                        .header("Auth0-Client", AUTH0_CLIENT)
                        .header("Origin", "https://auth0.openai.com")
                        .header("Referer", "$AUTH_BASE/authorize")
                        .build()
                ).execute().throwIfTransient()

                if (response.code !in 200..302) {
                    return@withContext AuthResult.Failure(
                        ResultStatus.AUTH_FAIL,
                        "identifier HTTP ${response.code}"
                    )
                }
                response = followToPage(response)
                val identifierBody = response.body?.string().orEmpty()
                state = extractState(identifierBody) ?: state

                // Step 3 — password: JSON body
                val passwordJson = JSONObject().apply {
                    put("client_id", CLIENT_ID)
                    put("redirect_uri", REDIRECT_URI)
                    put("response_type", "code")
                    put("scope", SCOPE)
                    put("audience", AUDIENCE)
                    put("state", state)
                    put("connection", "Username-Password-Authentication")
                    put("username", email)
                    put("password", password)
                }.toString().toRequestBody(JSON_MEDIA)

                response = client.newCall(
                    Request.Builder()
                        .url("$AUTH_BASE/u/login/password")
                        .post(passwordJson)
                        .header("Auth0-Client", AUTH0_CLIENT)
                        .header("Origin", "https://auth0.openai.com")
                        .header("Referer", "$AUTH_BASE/u/login/identifier")
                        .build()
                ).execute().throwIfTransient()

                val directCode = extractCode(response.header("Location").orEmpty())
                if (directCode != null) return@withContext exchange(response, directCode, email, password)

                response = followToPage(response)
                val passwordBody = response.body?.string().orEmpty()
                val inlineCode = extractCode(passwordBody)
                if (inlineCode != null) return@withContext exchange(response, inlineCode, email, password)

                // Step 4 — MFA if challenged
                if (isMfaChallenge(passwordBody)) {
                    if (totpSecret.isNullOrBlank()) {
                        return@withContext AuthResult.Failure(
                            ResultStatus.TWO_FA_FAIL,
                            "2FA challenge but no TOTP secret provided"
                        )
                    }
                    state = extractState(passwordBody) ?: state
                    val mfaCode = TotpEngine.generateCode(totpSecret)
                    val mfaJson = JSONObject().apply {
                        put("client_id", CLIENT_ID)
                        put("mfa_token", mfaCode)
                        put("otp", mfaCode)
                        put("state", state)
                    }.toString().toRequestBody(JSON_MEDIA)

                    response = client.newCall(
                        Request.Builder()
                            .url("$AUTH_BASE/u/mfa/authenticate")
                            .post(mfaJson)
                            .header("Auth0-Client", AUTH0_CLIENT)
                            .header("Origin", "https://auth0.openai.com")
                            .build()
                    ).execute().throwIfTransient()

                    val mfaCode2 = extractCode(response.header("Location").orEmpty())
                        ?: extractCode(followToPage(response).also { response = it }.body?.string().orEmpty())

                    if (mfaCode2 == null) {
                        return@withContext AuthResult.Failure(
                            ResultStatus.TWO_FA_FAIL,
                            "MFA rejected HTTP ${response.code}"
                        )
                    }
                    return@withContext exchange(response, mfaCode2, email, password)
                }

                val lower = passwordBody.lowercase()
                val reason = when {
                    "wrong email or password" in lower || "invalid" in lower -> "bad credentials"
                    "no account" in lower || "not found" in lower -> "account not found"
                    "too many" in lower || "rate" in lower -> "rate limited"
                    else -> "auth failed HTTP ${response.code}"
                }
                AuthResult.Failure(ResultStatus.AUTH_FAIL, reason)

            } catch (e: TransientHttpException) {
                throw e
            } catch (e: Exception) {
                AuthResult.Failure(ResultStatus.AUTH_FAIL, e.message ?: e.javaClass.simpleName)
            }
        }

    private fun exchange(source: Response, code: String, email: String, password: String): AuthResult {
        source.close()
        val tokenJson = JSONObject().apply {
            put("grant_type", "authorization_code")
            put("client_id", CLIENT_ID)
            put("code", code)
            put("redirect_uri", REDIRECT_URI)
        }.toString().toRequestBody("application/json".toMediaType())

        client.newCall(
            Request.Builder()
                .url("$AUTH_BASE/oauth/token")
                .post(tokenJson)
                .header("Auth0-Client", AUTH0_CLIENT)
                .build()
        ).execute().use { response ->
            response.throwIfTransient()
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful)
                return AuthResult.Failure(ResultStatus.AUTH_FAIL, "token exchange HTTP ${response.code}")
            val access = runCatching { JSONObject(body).getString("access_token") }.getOrElse {
                return AuthResult.Failure(ResultStatus.AUTH_FAIL, "no access_token in token response")
            }
            return AuthResult.Success(AuthSession(email, password, access, client))
        }
    }

    private fun followToPage(response: Response): Response {
        var current = response
        var hops = 0
        while (current.code in 301..308 && hops < 8) {
            val location = current.header("Location") ?: break
            val resolved = current.request.url.resolve(location) ?: break
            current.close()
            current = client.newCall(
                Request.Builder()
                    .url(resolved)
                    .header("Auth0-Client", AUTH0_CLIENT)
                    .build()
            ).execute()
            hops++
        }
        return current
    }
}
