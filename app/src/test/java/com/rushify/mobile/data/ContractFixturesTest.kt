package com.rushify.mobile.data

import java.io.File
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract check against real responses captured from the final Rushify backend (0.4.2, local mock data):
 * every fixture must decode with the app's real [AppJson] and models, every server field the app models
 * must still be present with a compatible type, and no JSON null may reach a non-nullable model field.
 */
@OptIn(ExperimentalSerializationApi::class)
class ContractFixturesTest {
    private val root: File = File(checkNotNull(javaClass.classLoader.getResource("rushify-0.4")).toURI())
    private val users = root.listFiles { f -> f.isDirectory }!!.sortedBy { it.name }

    private val map: Map<String, DeserializationStrategy<*>> = mapOf(
        "health" to Health.serializer(), "me" to Me.serializer(),
        "dashboard" to Dashboard.serializer(), "holdings-rollups" to Rollups.serializer(),
        "radar" to Radar.serializer(), "news" to News.serializer(), "news-refresh" to News.serializer(),
        "watchlists" to Watchlists.serializer(), "watchlists-refresh" to WatchlistRefresh.serializer(),
        "sync-status" to SyncStatus.serializer(), "snaptrade-status" to SnaptradeStatus.serializer(),
        "manual-quota" to Quota.serializer(), "sync-history" to ListSerializer(SyncLog.serializer()),
        "sync-log" to SyncLog.serializer(), "growth" to Growth.serializer(), "growth-daily" to Growth.serializer(),
        "benchmarks-day" to Benchmarks.serializer(), "benchmarks-monthly" to Benchmarks.serializer(),
        "dividend-dashboard" to Dividends.serializer(), "manual-wealth-series" to ManualWealthSeries.serializer(),
        "monzo-status" to MonzoStatus.serializer(), "monzo-refresh-if-stale" to MonzoRefreshResult.serializer(),
        "corporate-actions" to ListSerializer(CorporateAction.serializer()), "ticker-maps" to TickerMaps.serializer(),
        "credentials" to CredentialFlags.serializer(), "symbol-search" to ListSerializer(SymbolHit.serializer()),
        "symbol-quote" to SymbolQuote.serializer(), "manual" to ListSerializer(ManualHoldingOut.serializer()),
        "snaptrade-connections" to ListSerializer(SnaptradeConnection.serializer()),
        "t212-running" to T212Running.serializer(), "snaptrade-running" to SnaptradeRunning.serializer(),
    )

    private fun fixtures() = users.flatMap { u -> u.listFiles { f -> f.extension == "json" }!!.sortedBy { it.name }.map { u.name to it } }

    @Test fun everyEndpointFixtureHasAModelAndDecodes() {
        val all = fixtures()
        assertTrue("fixtures present", all.size > 100)
        for ((u, f) in all) {
            val ser = map[f.nameWithoutExtension] ?: error("no model mapped for ${f.name}")
            try {
                AppJson.decodeFromString(ser, f.readText())
            } catch (e: Exception) {
                throw AssertionError("$u/${f.name} failed to decode: ${e.message}", e)
            }
        }
    }

    @Test fun credentialsFixtureAlsoDecodesAsAiCredentialsStatus() {
        for (u in users) AppJson.decodeFromString(AiCredentialsStatus.serializer(), File(u, "credentials.json").readText())
    }

    @Test fun decodedFixturesSurviveACacheRoundTrip() {
        // The repository stores re-encoded JSON in Room and decodes it again on the next launch.
        for ((u, f) in fixtures()) {
            @Suppress("UNCHECKED_CAST") val ser = map[f.nameWithoutExtension] as kotlinx.serialization.KSerializer<Any>
            val first = AppJson.decodeFromString(ser, f.readText())
            val second = AppJson.decodeFromString(ser, AppJson.encodeToString(ser, first))
            assertEquals("$u/${f.name}", first, second)
        }
    }

    /** Non-nullable model fields that received a JSON null (coerceInputValues silently swaps in the default). */
    @Test fun noNullsReachNonNullableFields() {
        val bad = sortedSetOf<String>()
        for ((_, f) in fixtures()) walk(map.getValue(f.nameWithoutExtension).descriptor, Json.parseToJsonElement(f.readText()), f.nameWithoutExtension, null, bad)
        assertTrue("nulls for non-nullable fields: $bad", bad.isEmpty())
    }

    /** Fields the server sends that the app does not model, and modelled fields the server never sent. Printed for the audit. */
    @Test fun fieldDiffReport() {
        val extra = sortedSetOf<String>(); val seen = sortedSetOf<String>(); val declared = sortedSetOf<String>()
        for ((_, f) in fixtures()) walk(map.getValue(f.nameWithoutExtension).descriptor, Json.parseToJsonElement(f.readText()), f.nameWithoutExtension, extra, null, seen, declared)
        val missing = declared - seen
        File("build/contract-report.txt").apply { parentFile.mkdirs() }.writeText("SERVER-ONLY (app ignores):\n" + extra.joinToString("\n") + "\n\nMODELLED BUT NEVER SENT:\n" + missing.joinToString("\n") + "\n")
    }

    private fun walk(
        d: SerialDescriptor, el: JsonElement, path: String,
        extra: MutableSet<String>?, nulls: MutableSet<String>?,
        seen: MutableSet<String>? = null, declared: MutableSet<String>? = null, nonNull: Boolean = false,
    ) {
        if (el is JsonNull) { if (nonNull) nulls?.add(path); return }
        when {
            d.kind == StructureKind.CLASS && el is JsonObject -> {
                val names = (0 until d.elementsCount).map { d.getElementName(it) }
                names.forEach { declared?.add("${d.serialName.substringAfterLast('.')}.$it") }
                for ((k, v) in el) {
                    val i = d.getElementIndex(k)
                    if (i < 0) { extra?.add("${d.serialName.substringAfterLast('.')}.$k"); continue }
                    seen?.add("${d.serialName.substringAfterLast('.')}.$k")
                    val ed = d.getElementDescriptor(i)
                    walk(ed, v, "$path.$k", extra, nulls, seen, declared, nonNull = !ed.isNullable)
                }
            }
            d.kind == StructureKind.LIST && el is JsonArray -> el.forEach { walk(d.getElementDescriptor(0), it, "$path[]", extra, nulls, seen, declared, nonNull = !d.getElementDescriptor(0).isNullable) }
            d.kind == StructureKind.MAP && el is JsonObject -> el.values.forEach { walk(d.getElementDescriptor(1), it, "$path{}", extra, nulls, seen, declared, nonNull = !d.getElementDescriptor(1).isNullable) }
            else -> Unit
        }
    }

    @Test fun lightyearFixturesDecodeWithTheRealJsonConfig() {
        val dir = File(checkNotNull(javaClass.classLoader.getResource("fixtures")).toURI())
        AppJson.decodeFromString(LightyearStatus.serializer(), File(dir, "lightyear_status.json").readText())
        AppJson.decodeFromString(LightyearSyncResult.serializer(), File(dir, "lightyear_sync.json").readText())
        assertEquals(3, AppJson.decodeFromString(Rollups.serializer(), File(dir, "lightyear_rollups.json").readText()).accounts.size)
    }

    @Test fun propertyFixturesDecodeAndNoNullReachesNonNullableFields() {
        val dir = File(checkNotNull(javaClass.classLoader.getResource("fixtures")).toURI())
        val cases: Map<String, kotlinx.serialization.KSerializer<*>> = mapOf(
            "property_list" to PropertyList.serializer(), "property_calc" to PropertyCalc.serializer(), "property_calc_empty" to PropertyCalc.serializer(),
            "property_lookup" to PropertyLookup.serializer(), "property_sync_dashboard" to PropertyDashboardSync.serializer(), "property_active" to PropertyActiveResult.serializer(),
            "me_property_beta" to Me.serializer(),
        )
        val bad = sortedSetOf<String>(); val extra = sortedSetOf<String>()
        for ((name, ser) in cases) {
            val text = File(dir, "$name.json").readText()
            AppJson.decodeFromString(ser, text)
            walk(ser.descriptor, Json.parseToJsonElement(text), name, extra, bad)
        }
        // property_calc_empty legitimately holds nulls for nullable fields only; every server key must be modelled.
        assertTrue("nulls for non-nullable fields: $bad", bad.isEmpty())
        assertTrue("server keys the app does not model: $extra", extra.isEmpty())
        val calc = AppJson.decodeFromString(PropertyCalc.serializer(), File(dir, "property_calc.json").readText())
        assertEquals(2, calc.portfolio.propertyCount); assertEquals(5, calc.results!!.milestones.all.size); assertEquals(60, calc.results!!.projections.size)
        assertTrue(AppJson.decodeFromString(Me.serializer(), File(dir, "me_property_beta.json").readText()).propertyBetaEnabled)
        assertFalse(AppJson.decodeFromString(Me.serializer(), File(dir, "me.json").readText()).propertyBetaEnabled)
        assertFalse(AppJson.decodeFromString(PropertyCalc.serializer(), File(dir, "property_calc_empty.json").readText()).hasProperties)
    }
}
