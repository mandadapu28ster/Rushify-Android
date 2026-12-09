package com.rushify.mobile

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.rushify.mobile.data.CacheDb
import com.rushify.mobile.data.Me
import com.rushify.mobile.data.MemoryKeyValueStore
import com.rushify.mobile.data.Network
import com.rushify.mobile.data.RushifyRepository
import com.rushify.mobile.data.SessionManager
import java.util.concurrent.ConcurrentHashMap
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

fun fixture(name: String): String =
    object {}.javaClass.getResourceAsStream("/fixtures/$name")!!.bufferedReader().readText()

/** Real Room (in memory) + real Retrofit/OkHttp against an in-process MockWebServer. */
class DeviceEnv {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val server = MockWebServer().apply { start() }
    val session = SessionManager(MemoryKeyValueStore())
    val db: CacheDb = Room.inMemoryDatabaseBuilder(context, CacheDb::class.java).allowMainThreadQueries().build()
    private val client = Network.client(session, 3)
    val repo = RushifyRepository(Network.api(session, client), session, db.dao())
    val baseUrl: String get() = server.url("/").toString().trimEnd('/')
    private val routes = ConcurrentHashMap<String, (String) -> MockResponse>()
    private val bodyRoutes = ConcurrentHashMap<String, (String) -> MockResponse>()
    val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
    val fullPaths = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** Every non-GET request as "METHOD /path <body>", for asserting exactly what was written. */
    val written = java.util.concurrent.CopyOnWriteArrayList<String>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringBefore('?')}"
                requests += key
                fullPaths += request.path!!
                val body = request.body.readUtf8()
                if (request.method != "GET") written += "$key $body"
                bodyRoutes[key]?.let { return it(body) }
                return routes[key]?.invoke(request.path!!) ?: MockResponse().setResponseCode(404)
            }
        }
    }

    fun route(method: String, path: String, handler: () -> MockResponse) { routes["$method $path"] = { _ -> handler() } }
    /** Like [route], but the handler sees the request body, so a stateful fake can store what was posted. Takes precedence over [route] for the same method and path. */
    fun routeBody(method: String, path: String, handler: (String) -> MockResponse) { bodyRoutes["$method $path"] = handler }
    /** Like [route], but the handler sees the full request path (with query) to branch on parameters. */
    fun routeP(method: String, path: String, handler: (String) -> MockResponse) { routes["$method $path"] = handler }
    fun ok(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    fun count(method: String, path: String) = requests.count { it == "$method $path" }

    fun signedIn() {
        session.setServer(baseUrl)
        session.saveLogin("jwt", Me(id = 7, username = "TestUser"))
    }

    /**
     * View models started by a test keep refreshing and caching after the assertions are done. Closing the in-memory database
     * under them throws on a background coroutine and takes down the whole instrumentation process, so let requests go quiet first.
     */
    private fun settle() {
        // Adaptive: done as soon as nothing is in flight and no new request has arrived for two 50 ms polls (cap 3 s).
        var last = -1; var stable = 0
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end && stable < 2) {
            val n = requests.size
            if (n == last && client.dispatcher.runningCallsCount() == 0) stable++ else { stable = 0; last = n }
            Thread.sleep(50)
        }
        Thread.sleep(100)   // the cache write that follows the last response
    }

    fun close() { settle(); server.shutdown(); db.close() }
}


/**
 * A stateful stand-in for the server's Property valuation behaviour (MockWebServer only): one home, "home_1", whose own valuation can be set, cleared or left alone
 * by POST /api/property (number sets it, JSON null clears it, key absent keeps it), is reflected by /api/property/calculate, and is kept in step with the linked
 * Holdings line "PROP_home_1" both ways (PATCH of its home_value sets the valuation, and requires opened_date and opening_value_gbp as the real server does).
 */
class FakePropertyServer(private val env: DeviceEnv, startValuation: Double? = null, private val estimate: Double = 353850.0, private val holdingId: Int = 5) {
    @Volatile var valuation: Double? = startValuation
    @Volatile var holdingHomeValue: Double? = null          // null until the line is synced
    @Volatile var holdingOpened: String? = null
    @Volatile var holdingOpening: String? = null
    val saves = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun home(): kotlinx.serialization.json.JsonObject {
        val base = kotlinx.serialization.json.Json.parseToJsonElement(fixture("property_list.json")) as kotlinx.serialization.json.JsonObject
        val h = (base["properties"] as kotlinx.serialization.json.JsonArray)[0] as kotlinx.serialization.json.JsonObject
        return kotlinx.serialization.json.JsonObject(h + ("valuation_override" to (valuation?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)) +
            ("valuation_override_at" to (valuation?.let { kotlinx.serialization.json.JsonPrimitive("2026-12-09T10:00:00+00:00") } ?: kotlinx.serialization.json.JsonNull)))
    }

    fun listJson(): String = kotlinx.serialization.json.buildJsonObject {
        put("active_property_id", kotlinx.serialization.json.JsonPrimitive("home_1")); put("properties", kotlinx.serialization.json.JsonArray(listOf(home())))
    }.toString()

    fun calcJson(): String {
        val c = kotlinx.serialization.json.Json.parseToJsonElement(fixture("property_calc.json")) as kotlinx.serialization.json.JsonObject
        val results = c["results"] as kotlinx.serialization.json.JsonObject
        val v = valuation ?: estimate
        val sum = kotlinx.serialization.json.JsonObject((results["summary"] as kotlinx.serialization.json.JsonObject) + mapOf(
            "current_valuation" to kotlinx.serialization.json.JsonPrimitive(v),
            "valuation_source" to kotlinx.serialization.json.JsonPrimitive(if (valuation != null) "Your valuation" else "HM Land Registry UK HPI"),
        ))
        return kotlinx.serialization.json.JsonObject(c + mapOf("property" to home(), "results" to kotlinx.serialization.json.JsonObject(results + ("summary" to sum)))).toString()
    }

    /** What POST /api/property does with the field: number sets, null clears, absent keeps; the linked holdings line follows a change. */
    fun save(body: String): MockResponse {
        saves += body
        val o = kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject
        if (o.containsKey("valuation_override")) {
            val v = (o["valuation_override"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content?.toDouble()
            if (v != null && v <= 0) return env.ok("""{"detail":[{"msg":"Input should be greater than 0"}]}""", 422)
            if (v != valuation) { valuation = v; if (v != null && holdingHomeValue != null) holdingHomeValue = v }
        }
        return env.ok(listJson())
    }

    /** The holdings line as GET /api/portfolio/manual returns it (a line created by sync has no opened_date / opening_value_gbp). */
    fun manualJson(id: Int = holdingId) = """[{"id":$id,"asset_kind":"real_estate","symbol":"PROP_home_1","label":"My Home","broker_name":"Property Tracking","home_value":"${(holdingHomeValue ?: estimate).toLong()}","mortgage_balance":"212476.65","currency":"GBP","opened_date":${holdingOpened?.let { "\"$it\"" } ?: "null"},"opening_value_gbp":${holdingOpening?.let { "\"$it\"" } ?: "null"},"show_on_wealth_chart":true}]"""

    fun patchHolding(body: String): MockResponse {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject
        val od = (o["opened_date"] as? kotlinx.serialization.json.JsonPrimitive)?.content; val ov = (o["opening_value_gbp"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        if (od == null || ov == null) return env.ok("""{"detail":"opened_date and opening_value_gbp are required for property, cash savings, and other manual assets"}""", 400)
        holdingOpened = od; holdingOpening = ov
        (o["home_value"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it > 0 }?.let { holdingHomeValue = it; valuation = it }
        return env.ok("{}")
    }

    fun install() {
        env.routeBody("GET", "/api/property") { env.ok(listJson()) }
        env.routeBody("POST", "/api/property") { save(it) }
        env.routeBody("POST", "/api/property/calculate") { env.ok(calcJson()) }
        env.routeBody("POST", "/api/property/active") { env.ok(fixture("property_active.json")) }
        env.routeBody("GET", "/api/portfolio/manual") { env.ok(manualJson()) }
        env.routeBody("PATCH", "/api/portfolio/manual/$holdingId") { patchHolding(it) }
        env.route("GET", "/api/property/lookup/OX116GS") { env.ok(fixture("property_lookup.json")) }
    }
}
