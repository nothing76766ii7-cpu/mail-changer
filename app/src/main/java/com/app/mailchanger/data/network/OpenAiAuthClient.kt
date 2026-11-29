package com.app.mailchanger.data.network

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
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** 429 / 5xx from any step — the worker retries these with exponential backoff (PRD §5.6). */
class TransientHttpException(val httpCode: Int, message: String) : IOException(message)

internal fun Response.throwIfTransient(): Response {
    if (code == 429 || code in 500..599) {
        val snippet = runCatching { body?.string()?.take(200) ?: "" }.getOrDefault("")
        close()
        throw TransientHttpException(code, "HTTP $code $snippet")
    }
    return this
}

/** Session cookie persistence: filesDir/sessions/<sha256(email)>.json (PRD §7). */
class SessionCookieJar(private val storageDir: File, sessionKey: String) : CookieJar {

    private val file = File(storageDir, "$sessionKey.json")
    private val cookies = ConcurrentHashMap<String, Cookie>()

    init {
        load()
    }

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
                array.put(
                    JSONObject().apply {
                        put("name", c.name)
                        put("value", c.value)
                        put("domain", c.domain)
                        put("path", c.path)
                        put("expiresAt", c.expiresAt)
                        put("secure", c.secure)
                        put("httpOnly", c.httpOnly)
                        put("hostOnly", c.hostOnly)
                    }
                )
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
                runCatching { cookies["${o.getString("name")}|${o.getString("domain")}|${o.getString("path")}"] = builder.build() }
            }
        }
    }
}

/**
 * One OkHttpClient per (proxy, account): cookie jar is per account, proxy is round-robin
 * per PRD §5.6. Redirects are OFF — login steps capture Location headers carrying the
 * authorization code instead of letting OkHttp consume them.
 */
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
        return clientCache.computeIfAbsent("$proxyKey|${sha256Hex(email)}") { _ ->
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
                            .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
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
                        if (response.code == 407) {
                            response.request.newBuilder()
                                .header("Proxy-Authorization", okhttp3.Credentials.basic(user, pass))
                                .build()
                        } else null
                    }
                }
            }
            builder.build()
        }
    }

    /** `host:port` = SOCKS (PRD default), `socks5://` explicit, `http://` = HTTP proxy. */
    private fun parseProxy(spec: String?): Pair<Proxy, Pair<String, String>?>? {
        val raw = spec?.trim().orEmpty()
        if (raw.isEmpty()) return null

        var rest = raw
        var type = Proxy.Type.SOCKS
        for (prefix in listOf("socks5://" to Proxy.Type.SOCKS, "socks4://" to Proxy.Type.SOCKS, "http://" to Proxy.Type.HTTP, "https://" to Proxy.Type.HTTP)) {
            if (rest.startsWith(prefix.first)) {
                rest = rest.removePrefix(prefix.first)
                type = prefix.second
                break
            }
        }

        var auth: Pair<String, String>? = null
        if ('@' in rest) {
            val at = rest.lastIndexOf('@')
            val userinfo = rest.substring(0, at)
            rest = rest.substring(at + 1)
            val colon = userinfo.indexOf(':')
            require(colon > 0) { "proxy userinfo needs user:pass" }
            auth = userinfo.substring(0, colon) to userinfo.substring(colon + 1)
        }

        val parts = rest.split(":")
        require(parts.size == 2 && parts[0].isNotEmpty()) { "proxy needs host:port" }
        val port = parts[1].toIntOrNull()
        require(port != null && port in 1..65535) { "bad proxy port" }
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

/**
 * PRD §5.3 OpenAI login flow:
 *   GET /u/login/identifier form -> password form -> (MFA JSON) -> token exchange.
 * Redirects handled manually so `?code=` never gets consumed by the client.
 */
class OpenAiAuthClient(private val client: OkHttpClient) {

    suspend fun login(email: String, password: String, totpSecret: String?): AuthResult =
        withContext(Dispatchers.IO) {
            try {
                // Step 1 — authorize: pick up state + CSRF cookie off the login page
                val stateSeed = randomToken()
                val authorizeUrl = "$AUTH_BASE/authorize".toHttpUrl().newBuilder()
                    .addQueryParameter("response_type", "code")
                    .addQueryParameter("client_id", CLIENT_ID)
                    .addQueryParameter("redirect_uri", REDIRECT_URI)
                    .addQueryParameter("scope", SCOPE)
                    .addQueryParameter("state", stateSeed)
                    .addQueryParameter("nonce", randomToken())
                    .build()
                var response = client.newCall(Request.Builder().url(authorizeUrl).build()).execute()
                val startBody = followToPage(response).also { response = it }.body?.string().orEmpty()
                var state = extractState(startBody) ?: stateSeed

                // Step 2 — identifier
                val identifierForm = FormBody.Builder()
                    .add("username", email)
                    .add("state", state)
                    .add("action", "default")
                    .build()
                response = client.newCall(
                    Request.Builder().url("$AUTH_BASE/u/login/identifier").post(identifierForm).build()
                ).execute().throwIfTransient()
                val identifierBody = followToPage(response).also { response = it }.body?.string().orEmpty()
                if (response.code !in 200..299) {
                    return@withContext AuthResult.Failure(ResultStatus.AUTH_FAIL, "identifier HTTP ${response.code}")
                }
                state = extractState(identifierBody) ?: state

                // Step 3 — password
                val passwordForm = FormBody.Builder()
                    .add("username", email)
                    .add("password", password)
                    .add("state", state)
                    .add("action", "default")
                    .build()
                response = client.newCall(
                    Request.Builder().url("$AUTH_BASE/u/login/password").post(passwordForm).build()
                ).execute().throwIfTransient()

                val directCode = extractCode(response.header("Location").orEmpty())
                if (directCode != null) {
                    return@withContext exchange(response, directCode, email, password)
                }

                val passwordPage = followToPage(response).also { response = it }.body?.string().orEmpty()
                val inlineCode = extractCode(passwordPage)
                if (inlineCode != null) {
                    return@withContext exchange(response, inlineCode, email, password)
                }

                if (isMfaChallenge(passwordPage)) {
                    if (totpSecret.isNullOrBlank()) {
                        return@withContext AuthResult.Failure(
                            ResultStatus.TWO_FA_FAIL,
                            "2FA challenge, no TOTP secret on input line"
                        )
                    }
                    state = extractState(passwordPage) ?: state

                    // Step 4 — MFA, fresh code at the moment of use
                    val mfaCode = TotpEngine.generateCode(totpSecret)
                    val mfaBody = JSONObject()
                        .put("mfa_code", mfaCode)
                        .put("state", state)
                        .toString()
                        .toRequestBody(JSON_MEDIA)
                    response = client.newCall(
                        Request.Builder().url("$AUTH_BASE/u/mfa/authenticate").post(mfaBody).build()
                    ).execute().throwIfTransient()

                    val mfaCodeFound = extractCode(response.header("Location").orEmpty())
                        ?: extractCode(followToPage(response).also { response = it }.body?.string().orEmpty())
                    if (mfaCodeFound == null) {
                        return@withContext AuthResult.Failure(
                            ResultStatus.TWO_FA_FAIL,
                            "MFA rejected HTTP ${response.code}"
                        )
                    }
                    return@withContext exchange(response, mfaCodeFound, email, password)
                }

                val lower = passwordPage.lowercase()
                val reason = when {
                    "invalid" in lower && "password" in lower -> "bad password"
                    "no account" in lower || "not found" in lower -> "no such account"
                    "too many" in lower || "rate" in lower -> "rate limited at password step"
                    else -> "no code, no MFA challenge (HTTP ${response.code})"
                }
                AuthResult.Failure(ResultStatus.AUTH_FAIL, reason)
            } catch (e: TransientHttpException) {
                // 429/5xx must reach the worker's withRetry — rethrow, don't flatten
                throw e
            } catch (e: Exception) {
                AuthResult.Failure(ResultStatus.AUTH_FAIL, e.message ?: e.javaClass.simpleName)
            }
        }

    private fun exchange(source: Response, code: String, email: String, password: String): AuthResult {
        val tokenForm = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", REDIRECT_URI)
            .add("client_id", CLIENT_ID)
            .build()
        source.close()
        client.newCall(Request.Builder().url("$AUTH_BASE/oauth/token").post(tokenForm).build()).execute().use { response ->
            response.throwIfTransient()
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return AuthResult.Failure(ResultStatus.AUTH_FAIL, "token exchange HTTP ${response.code}")
            }
            val access = runCatching { JSONObject(body).getString("access_token") }
                .getOrElse {
                    return AuthResult.Failure(ResultStatus.AUTH_FAIL, "no access_token in exchange response")
                }
            return AuthResult.Success(AuthSession(email, password, access, client))
        }
    }

    /** Follow 3xx chains to the landing page (manual — redirect capture happens elsewhere). */
    private fun followToPage(response: Response): Response {
        var current = response
        var hops = 0
        while (current.code in 301..308 && hops < 5) {
            val location = current.header("Location") ?: break
            val resolved = current.request.url.resolve(location) ?: break
            current.close()
            current = client.newCall(Request.Builder().url(resolved).build()).execute()
            hops++
        }
        return current
    }

    private fun extractCode(haystack: String): String? =
        CODE_IN_URL.find(haystack)?.groupValues?.get(1)
            ?: CODE_IN_JSON.find(haystack)?.groupValues?.get(1)

    private fun extractState(haystack: String): String? =
        STATE_INPUT_NAME_FIRST.find(haystack)?.groupValues?.get(1)
            ?: STATE_INPUT_VALUE_FIRST.find(haystack)?.groupValues?.get(1)
            ?: STATE_JSON.find(haystack)?.groupValues?.get(1)

    private fun isMfaChallenge(body: String): Boolean {
        val lower = body.lowercase()
        return "\"mfa\"" in lower || "multi-factor" in lower || "mfa_required" in lower ||
            ("\"amr\"" in lower && "mfa" in lower)
    }

    private fun randomToken(): String =
        (1..24).map { ALPHA[Random.nextInt(ALPHA.length)] }.joinToString("")

    private companion object {
        const val AUTH_BASE = "https://auth.openai.com"
        // FILL: ChatGPT web OAuth client_id — open chatgpt.com's login in a browser,
        // copy client_id off the /authorize request it issues. Endpoint shapes follow
        // PRD §5.3 and are unverified against the live service from this bench.
        const val CLIENT_ID = "FILL_CLIENT_ID"
        const val REDIRECT_URI = "https://chatgpt.com/"
        const val SCOPE = "openid profile email"
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        const val ALPHA = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        val CODE_IN_URL = Regex("""[?&#]code=([^&"'\s]+)""")
        val CODE_IN_JSON = Regex(""""code"\s*:\s*"([^"]+)"""")
        val STATE_INPUT_NAME_FIRST = Regex("""name=["']state["'][^>]*value=["']([^"']+)["']""")
        val STATE_INPUT_VALUE_FIRST = Regex("""value=["']([^"']+)["'][^>]*name=["']state["']""")
        val STATE_JSON = Regex(""""state"\s*:\s*"([^"]+)"""")
    }
}
