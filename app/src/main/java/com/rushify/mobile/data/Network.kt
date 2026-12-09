package com.rushify.mobile.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/** Rewrites scheme/host/port to the stored server, so the stored scheme can never change silently. */
class BaseUrlInterceptor(private val session: SessionManager) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val target = session.current.serverUrl?.toHttpUrlOrNull() ?: return chain.proceed(req)
        val url = req.url.newBuilder().scheme(target.scheme).host(target.host).port(target.port).build()
        return chain.proceed(req.newBuilder().url(url).build())
    }
}

/** Marks a call that must not carry the session token and must not end the session when it returns 401. */
const val NO_AUTH_HEADER = "X-No-Auth"

class AuthInterceptor(private val session: SessionManager, private val refresher: TokenRefresher? = null) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        // Public endpoints (change password): a 401 there means "wrong password", not "session expired".
        if (chain.request().header(NO_AUTH_HEADER) != null) {
            return chain.proceed(chain.request().newBuilder().removeHeader(NO_AUTH_HEADER).removeHeader("Authorization").build())
        }
        val token = session.current.token
        val req = if (token != null) chain.request().newBuilder().header("Authorization", "Bearer $token").build() else chain.request()
        val resp = chain.proceed(req)
        if (resp.code != 401 || token == null) return resp
        if (refresher == null || !session.current.hasRefreshToken) { session.expire(); return resp } // legacy session: a 401 ends it, as before
        // Refresh once, retry once. The refresh itself is serialised by the refresher's mutex.
        return when (kotlinx.coroutines.runBlocking { refresher.refreshAfter401(token) }) {
            RefreshOutcome.Refreshed -> {
                val fresh = session.current.token
                if (fresh == null) resp else { resp.close(); val retry = chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer $fresh").build()); retry }
            }
            RefreshOutcome.SignedOut, RefreshOutcome.NoRefreshToken, RefreshOutcome.NotNeeded -> { if (session.current.token == token) session.expire(); resp }
            // Could not reach or trust the server just now: keep the session, surface a retryable network error.
            RefreshOutcome.Transient -> { resp.close(); throw IOException("Could not renew the session right now. Will retry.") }
        }
    }
}

object Network {
    fun client(session: SessionManager, timeoutSec: Long = 30, refresher: TokenRefresher? = null): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(BaseUrlInterceptor(session))
        .addInterceptor(AuthInterceptor(session, refresher))
        .followSslRedirects(false) // never follow an HTTPS -> HTTP redirect
        .connectTimeout(timeoutSec, TimeUnit.SECONDS)
        .readTimeout(timeoutSec, TimeUnit.SECONDS)
        .build()

    /** The production wiring: the refresher talks through a client that has no refresh logic of its own, so it can never recurse. */
    class Stack(val api: ApiService, val refresher: TokenRefresher)

    fun stack(session: SessionManager, timeoutSec: Long = 30): Stack {
        val plain = api(session, client(session, timeoutSec))
        val refresher = TokenRefresher(session, { plain.refresh(it) })
        return Stack(api(session, client(session, timeoutSec, refresher)), refresher)
    }

    fun api(session: SessionManager, client: OkHttpClient = client(session)): ApiService =
        Retrofit.Builder()
            .baseUrl("http://localhost/") // placeholder; BaseUrlInterceptor swaps in the real server
            .client(client)
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
}
