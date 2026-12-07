package com.rushify.mobile.ui

import com.rushify.mobile.TestEnv
import com.rushify.mobile.data.ApiError
import com.rushify.mobile.data.AppJson
import com.rushify.mobile.data.Dashboard
import com.rushify.mobile.data.LightyearStatus
import com.rushify.mobile.data.LightyearSyncResult
import com.rushify.mobile.data.Rollups
import com.rushify.mobile.fixture
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LightyearTest {
    private val rows = AppJson.decodeFromString(Dashboard.serializer(), fixture("lightyear_dashboard.json")).rows
    private val rollups = AppJson.decodeFromString(Rollups.serializer(), fixture("lightyear_rollups.json"))
    private fun d(s: String) = BigDecimal(s)
    private fun groups(ex: ExposureFilter = ExposureFilter.All) = HoldingGroups.build(rows, "", HoldingSort.Value, rollups, ex)
    private fun ly() = groups().filter { it.kind == GroupKind.LIGHTYEAR }

    // ---- grouping ----
    @Test fun oneGroupPerLightyearAccountTitledWithTheBrokerLabel() {
        val g = ly().filter { it.rows.isNotEmpty() }
        assertEquals(setOf("Lightyear · ISA", "Lightyear · Cash ISA", "Lightyear · Invest"), g.map { it.name }.toSet())
        assertEquals(setOf("lightyear:abc-isa", "lightyear:cash-9", "lightyear:inv-1"), g.map { it.accountRef }.toSet())
        assertTrue(g.all { it.brokerLike })
    }

    @Test fun cashRowsAreNotPositionsAndCashOnlyAccountStillShows() {
        val isa = ly().first { it.name == "Lightyear · ISA" }
        assertEquals(1, isa.positionCount); assertEquals(d("50.00"), isa.cashValue); assertEquals(d("350.00"), isa.totalValue)
        val cashOnly = ly().first { it.name == "Lightyear · Cash ISA" }
        assertEquals(0, cashOnly.positionCount); assertEquals(d("1000.00"), cashOnly.cashValue); assertEquals(d("1000.00"), cashOnly.totalValue)
        assertTrue(cashOnly.hasCash)
        assertEquals(d("0"), cashOnly.account!!.listedInvestmentsMvBaseSum)
    }

    @Test fun lightyearGroupsSitAfterCsvAndBeforeMonzoAndManual() {
        val kinds = groups().map { it.kind }
        assertTrue(kinds.indexOf(GroupKind.T212) < kinds.indexOf(GroupKind.LIGHTYEAR))
        assertEquals(kinds.sortedBy { listOf(GroupKind.T212, GroupKind.SNAPTRADE, GroupKind.CSV, GroupKind.LIGHTYEAR, GroupKind.MONZO).indexOf(it) }, kinds)
    }

    @Test fun closedHistoryLinesAttachToTheirAccountAndOrphanAccountsGetABlock() {
        val isa = ly().first { it.name == "Lightyear · ISA" }
        assertEquals(listOf("TSLA"), isa.closed.map { it.brokerTicker })
        val orphan = ly().single { it.rows.isEmpty() }
        assertEquals("Lightyear · Invest (old)", orphan.name); assertEquals(listOf("NFLX"), orphan.closed.map { it.brokerTicker })
    }

    @Test fun closedFilterShowsLightyearClosedLinesAndHidesCashAndOpenRows() {
        val g = groups(ExposureFilter.Closed).filter { it.kind == GroupKind.LIGHTYEAR }
        assertEquals(setOf("TSLA", "NFLX"), g.flatMap { it.closed }.map { it.brokerTicker }.toSet())
        assertTrue(g.flatMap { it.rows }.isEmpty())
    }

    @Test fun brokerSourceHelpersTreatLightyearLikeABroker() {
        val cash = rows.first { it.ticker == "CASH.lightyear.1" }; val aapl = rows.first { it.ticker == "AAPL" }
        assertTrue(HoldingsLogic.isBrokerCash(cash)); assertFalse(HoldingsLogic.isBrokerListedEquityRow(cash))
        assertTrue(HoldingsLogic.isBrokerListedEquityRow(aapl))
    }

    // ---- rollup matching ----
    @Test fun rollupMatchesOnLowercasedBrokerAccountRefAndTicker() {
        val aapl = rows.first { it.ticker == "AAPL" }; val msft = rows.first { it.ticker == "MSFT" }
        val line = rollups.lines.first { it.brokerTicker == "AAPL" }
        assertTrue(HoldingsLogic.rollupMatchesListedRow(line, aapl))
        assertFalse(HoldingsLogic.rollupMatchesListedRow(line, msft))
        assertFalse(HoldingsLogic.rollupMatchesListedRow(line, aapl.copy(brokerAccountRef = "lightyear:other")))
        assertFalse(HoldingsLogic.rollupMatchesListedRow(line, aapl.copy(brokerAccountRef = null)))
        assertEquals(line, HoldingsLogic.findRollupForRow(aapl, rollups.lines))
    }

    @Test fun summariesIncludeLightyearAfterT212() {
        val s = AccountSummaries.build(rollups.copy(accounts = rollups.accounts + com.rushify.mobile.data.RollupAccount(source = "t212", accountRef = "t212:invest")), rows)
        assertEquals(listOf("t212", "lightyear", "lightyear", "lightyear"), s.map { it.source })
        assertEquals("Lightyear · ISA", s.first { it.source == "lightyear" }.label)
    }

    @Test fun institutionLabelIsLightyear() {
        for (r in rows.filter { it.source == "lightyear" }) assertEquals("Lightyear", Custodian.institutionKey(r))
        assertEquals("Lightyear", Custodian.institutionKey(rows.first { it.ticker == "AAPL" }.copy(brokerLabel = null)))
    }

    @Test fun homePositionCountIgnoresLightyearCash() = assertEquals(3, listedPositionCount(rows))

    // ---- decoding ----
    @Test fun statusAndSyncPayloadsDecodeWithUnknownKeysAndNullables() {
        val st = AppJson.decodeFromString(LightyearStatus.serializer(), fixture("lightyear_status.json"))
        assertTrue(st.connected); assertEquals(7, st.holdingsCount); assertEquals(2, st.balanceRows); assertNull(st.lastError)
        assertEquals(3, st.manualSync!!.maxPer24h); assertEquals(2, st.manualSync!!.remaining)
        val r = AppJson.decodeFromString(LightyearSyncResult.serializer(), fixture("lightyear_sync.json"))
        assertEquals(2, r.sync!!.accounts); assertEquals(12, r.sync!!.fills); assertEquals(1, r.manualSync!!.remaining); assertEquals(1, r.sync!!.errors!!.size)
        val bare = AppJson.decodeFromString(LightyearSyncResult.serializer(), """{"sync":{"accounts":1,"holdings":0,"balances":1}}""")
        assertNull(bare.sync!!.fills); assertNull(bare.sync!!.errors); assertNull(bare.manualSync)
        val none = AppJson.decodeFromString(LightyearStatus.serializer(), """{"connected":false,"status":null}""")
        assertFalse(none.connected); assertNull(none.status); assertEquals(3, lightyearRemaining(none))
    }

    @Test fun uiRulesDisableAtZeroAndWhenNotConnected() {
        val st = AppJson.decodeFromString(LightyearStatus.serializer(), fixture("lightyear_status.json"))
        assertTrue(lightyearCanSync(st)); assertEquals("Sync Lightyear (2 of 3 left today)", lightyearButtonLabel(st, false))
        val zero = st.copy(manualSync = st.manualSync!!.copy(remaining = 0, usedInWindow = 3))
        assertFalse(lightyearCanSync(zero)); assertEquals("Sync Lightyear (0 of 3 left today)", lightyearButtonLabel(zero, false))
        assertFalse(lightyearCanSync(st.copy(connected = false, status = null)))
        val nr = st.copy(status = "needs_reconnect")
        assertFalse(lightyearCanSync(nr)); assertTrue(lightyearNeedsReconnect(nr)); assertEquals("Needs reconnect", lightyearLabel(nr))
        assertFalse(lightyearCanSync(null))
    }

    // ---- network ----
    private lateinit var env: TestEnv
    @Before fun setUp() { Dispatchers.setMain(Dispatchers.Unconfined); env = TestEnv(); env.signedIn() }
    @After fun tearDown() { env.shutdown(); Dispatchers.resetMain() }
    private fun <T> await(flow: StateFlow<T>, cond: (T) -> Boolean): T = runBlocking { withTimeout(6_000) { flow.first(cond) } }

    @Test fun statusLoadsAndSyncRefreshesQuota() {
        var synced = false
        env.route("GET", "/api/lightyear/status") { env.ok(fixture(if (synced) "lightyear_sync.json" else "lightyear_status.json")) }
        env.route("POST", "/api/lightyear/sync") { synced = true; env.ok(fixture("lightyear_sync.json")) }
        val vm = LightyearViewModel(env.repo); vm.load()
        assertEquals(2, await(vm.state) { it.data != null }.data!!.value.manualSync!!.remaining)
        vm.syncNow()
        val s = await(vm.sync) { it.message != null }
        assertFalse(s.message, s.failed); assertTrue(s.message!!.startsWith("Synced 2 accounts, 7 holdings and 2 balances"))
        assertEquals(1, await(vm.state) { it.data?.value?.manualSync?.remaining == 1 }.data!!.value.manualSync!!.remaining)
        assertEquals(1, env.count("POST", "/api/lightyear/sync"))
    }

    @Test fun limit429AndRunning409ShowTheServerDetail() {
        env.route("GET", "/api/lightyear/status") { env.ok(fixture("lightyear_status.json")) }
        env.route("POST", "/api/lightyear/sync") { env.ok("""{"detail":"Manual sync limit reached: 3 per 24 hours."}""", 429) }
        val vm = LightyearViewModel(env.repo); vm.load(); await(vm.state) { it.data != null }
        vm.syncNow()
        val s = await(vm.sync) { it.message != null }
        assertTrue(s.failed); assertEquals("Manual sync limit reached: 3 per 24 hours.", s.message)
        env.route("POST", "/api/lightyear/sync") { env.ok("""{"detail":"Lightyear sync already running"}""", 409) }
        vm.syncNow()
        assertEquals("Lightyear sync already running", await(vm.sync) { it.message?.contains("already running") == true }.message)
        env.route("POST", "/api/lightyear/sync") { env.ok("""{"detail":"needs_reconnect"}""", 409) }
        vm.syncNow()
        assertEquals("needs_reconnect", await(vm.sync) { it.message == "needs_reconnect" }.message)
    }

    @Test fun upstream502IsAFailureAndEmpty204IsSuccess() {
        env.route("POST", "/api/lightyear/sync") { env.ok("""{"detail":"Lightyear unavailable"}""", 502) }
        val e = runBlocking { try { env.repo.lightyearSyncNow(); null } catch (e: ApiError) { e } }
        assertTrue(e is ApiError.Server && e.code == 502)
        env.route("POST", "/api/lightyear/sync") { MockResponse().setResponseCode(204) }
        assertNull(runBlocking { env.repo.lightyearSyncNow() })
        assertNotNull(e)
    }

    @Test fun nothingContactsLightyearUnlessAsked() {
        env.route("GET", "/api/lightyear/status") { env.ok(fixture("lightyear_status.json")) }
        val vm = LightyearViewModel(env.repo); vm.load(); await(vm.state) { it.data != null }
        assertEquals(0, env.count("POST", "/api/lightyear/sync"))
    }
}
