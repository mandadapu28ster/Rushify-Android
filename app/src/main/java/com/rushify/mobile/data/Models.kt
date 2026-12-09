package com.rushify.mobile.data

import java.math.BigDecimal
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive

val AppJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    isLenient = true
}

/** Backend Decimals arrive as JSON strings (sometimes numbers). Never parse via Double. */
object BigDecimalSerializer : KSerializer<BigDecimal> {
    override val descriptor = PrimitiveSerialDescriptor("BigDecimal", PrimitiveKind.STRING)
    override fun deserialize(decoder: Decoder): BigDecimal {
        val el = (decoder as? JsonDecoder)?.decodeJsonElement()
        val text = (el as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: decoder.decodeString()
        return BigDecimal(text.trim())
    }
    override fun serialize(encoder: Encoder, value: BigDecimal) = encoder.encodeString(value.toPlainString())
}

typealias Dec = @Serializable(with = BigDecimalSerializer::class) BigDecimal

@Serializable
data class Health(val status: String = "", val app: String = "", val version: String = "", @SerialName("git_sha") val gitSha: String? = null)

/** `client=mobile` asks the server for a short access token plus a rotating refresh token (without it: the old 7-day token). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    @EncodeDefault val client: String = "mobile",
    @SerialName("device_name") @EncodeDefault val deviceName: String = DeviceInfo.name(),
    @EncodeDefault val platform: String = "android",
)

/** The device label shown in "Signed-in devices", e.g. "Google Pixel 10 (Android 16)". Never throws (Build fields are null in JVM unit tests). */
object DeviceInfo {
    fun name(
        manufacturer: String? = runCatching { android.os.Build.MANUFACTURER }.getOrNull(),
        model: String? = runCatching { android.os.Build.MODEL }.getOrNull(),
        release: String? = runCatching { android.os.Build.VERSION.RELEASE }.getOrNull(),
    ): String {
        val m = manufacturer?.trim().orEmpty().replaceFirstChar { it.uppercase() }
        val d = model?.trim().orEmpty()
        val device = when {
            d.isEmpty() -> m
            m.isEmpty() || d.startsWith(m, ignoreCase = true) -> d.replaceFirstChar { it.uppercase() }
            else -> "$m $d"
        }.ifEmpty { "Android device" }
        val v = release?.trim().orEmpty()
        return (if (v.isEmpty()) device else "$device (Android $v)").take(80)
    }
}

/** Login and refresh share this shape. Refresh fields are absent for a legacy (non-mobile) login. */
@Serializable
data class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "bearer",
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("refresh_expires_at") val refreshExpiresAt: String? = null,
    @SerialName("session_expires_at") val sessionExpiresAt: String? = null,
) {
    /** Keeps the secrets out of logs and crash reports. */
    override fun toString() = "TokenResponse(expiresIn=$expiresIn, refreshExpiresAt=$refreshExpiresAt, sessionExpiresAt=$sessionExpiresAt)"
}

@Serializable data class RefreshRequest(@SerialName("refresh_token") val refreshToken: String) { override fun toString() = "RefreshRequest()" }
@Serializable data class LogoutRequest(@SerialName("refresh_token") val refreshToken: String) { override fun toString() = "LogoutRequest()" }

@Serializable
data class DeviceItem(
    val id: String,
    @SerialName("device_name") val deviceName: String = "",
    val platform: String = "",
    @SerialName("signed_in_at") val signedInAt: String? = null,
    @SerialName("last_used_at") val lastUsedAt: String? = null,
    @SerialName("session_expires_at") val sessionExpiresAt: String? = null,
    val current: Boolean = false,
)

@Serializable data class DeviceList(val devices: List<DeviceItem> = emptyList())

@Serializable
data class Me(
    val id: Int,
    val email: String = "",
    val username: String = "",
    val role: String = "user",
    @SerialName("base_currency") val baseCurrency: String = "GBP",
    @SerialName("snaptrade_configured") val snaptradeConfigured: Boolean = false,
    /** Server-side gate for the Property (Beta) screens; already true for admins. */
    @SerialName("property_beta_enabled") val propertyBetaEnabled: Boolean = false,
)

@Serializable
data class SectorSlice(val sector: String = "", @SerialName("value_base") val valueBase: Dec? = null, @SerialName("weight_pct") val weightPct: Dec? = null)

@Serializable
data class BreakdownSlice(val bucket: String = "", @SerialName("value_base") val valueBase: Dec? = null, @SerialName("weight_pct") val weightPct: Dec? = null)

@Serializable
data class HoldingRow(
    val ticker: String = "",
    @SerialName("instrument_name") val instrumentName: String? = null,
    val source: String = "",
    @SerialName("broker_label") val brokerLabel: String? = null,
    @SerialName("account_kind") val accountKind: String? = null,
    val sector: String? = null,
    @SerialName("asset_kind") val assetKind: String? = null,
    @SerialName("manual_holding_id") val manualHoldingId: Int? = null,
    @SerialName("snaptrade_account_id") val snaptradeAccountId: String? = null,
    @SerialName("broker_account_ref") val brokerAccountRef: String? = null,
    val quantity: Dec? = null,
    @SerialName("avg_price") val avgPrice: Dec? = null,
    @SerialName("current_price") val currentPrice: Dec? = null,
    val currency: String? = null,
    @SerialName("market_value_base") val marketValueBase: Dec? = null,
    @SerialName("cost_base") val costBase: Dec? = null,
    @SerialName("pnl_stock_base") val pnlStockBase: Dec? = null,
    @SerialName("pe_ratio") val peRatio: Dec? = null,
    @SerialName("dividend_yield") val dividendYield: Dec? = null,
    val roe: Dec? = null,
    @SerialName("debt_to_equity") val debtToEquity: Dec? = null,
    @SerialName("profit_margin") val profitMargin: Dec? = null,
    @SerialName("pb_ratio") val pbRatio: Dec? = null,
    @SerialName("peg_ratio") val pegRatio: Dec? = null,
    @SerialName("price_to_sales") val priceToSales: Dec? = null,
    val revenue: Dec? = null,
    @SerialName("pnl_currency_effect") val pnlCurrencyEffect: Dec? = null,
    @SerialName("cost_base_gbp") val costBaseGbp: Dec? = null,
    @SerialName("fx_to_base") val fxToBase: Dec? = null,
    @SerialName("manual_broker_name") val manualBrokerName: String? = null,
    @SerialName("quote_type") val quoteType: String? = null,
    @SerialName("purchase_date") val purchaseDate: String? = null,
    @SerialName("sold_out_at") val soldOutAt: String? = null,
)

@Serializable
data class Dashboard(
    @SerialName("base_currency") val baseCurrency: String = "GBP",
    @SerialName("total_market_value_base") val totalMarketValueBase: Dec? = null,
    @SerialName("total_cost_base") val totalCostBase: Dec? = null,
    @SerialName("total_pnl_base") val totalPnlBase: Dec? = null,
    @SerialName("total_realised_pnl_base") val totalRealisedPnlBase: Dec? = null,
    @SerialName("portfolio_xirr_annual") val portfolioXirrAnnual: Dec? = null,
    @SerialName("portfolio_xirr_note") val portfolioXirrNote: String? = null,
    @SerialName("dividend_income_total_base") val dividendIncomeTotalBase: Dec? = null,
    @SerialName("dividend_income_broker_cash_base") val dividendIncomeBrokerCashBase: Dec? = null,
    @SerialName("sector_allocation") val sectorAllocation: List<SectorSlice> = emptyList(),
    val rows: List<HoldingRow> = emptyList(),
    @SerialName("net_worth_total_base") val netWorthTotalBase: Dec? = null,
    @SerialName("net_worth_breakdown") val netWorthBreakdown: List<BreakdownSlice> = emptyList(),
    @SerialName("ticker_map_attention_count") val tickerMapAttentionCount: Int = 0,
    @SerialName("manual_basis_incomplete_count") val manualBasisIncompleteCount: Int = 0,
    @SerialName("non_equity_manual_gain_total_base") val nonEquityManualGainTotalBase: Dec? = null,
    @SerialName("non_equity_manual_basis_lines") val nonEquityManualBasisLines: Int = 0,
    @SerialName("non_equity_manual_annualized_pct") val nonEquityManualAnnualizedPct: Dec? = null,
    @SerialName("broker_listed_market_value_base") val brokerListedMarketValueBase: Dec? = null,
    @SerialName("manual_listed_market_value_base") val manualListedMarketValueBase: Dec? = null,
    @SerialName("listed_eod_close_as_of") val listedEodCloseAsOf: String? = null,
    @SerialName("as_of") val asOf: String? = null,
)

@Serializable
data class RadarDimension(val key: String = "", val label: String = "", val score: Int = 0, @SerialName("coverage_pct") val coveragePct: Int = 0)

@Serializable
data class RadarNote(val kind: String = "", val text: String = "")

@Serializable
data class RadarAccount(val key: String = "", val label: String = "", @SerialName("listed_mv_base") val listedMvBase: Dec? = null, @SerialName("position_count") val positionCount: Int = 0)

@Serializable
data class RadarBucket(
    val key: String = "", val label: String = "",
    @SerialName("stock_count") val stockCount: Int = 0,
    @SerialName("mv_pct") val mvPct: Int = 0,
    val tickers: List<String> = emptyList(),
)

@Serializable
data class Radar(
    @SerialName("scope_key") val scopeKey: String = "overall",
    @SerialName("scope_label") val scopeLabel: String = "",
    val headline: String? = null,
    val summary: String? = null,
    @SerialName("health_score") val healthScore: Dec? = null,
    @SerialName("health_max") val healthMax: Dec? = null,
    val dimensions: List<RadarDimension> = emptyList(),
    val rewards: List<RadarNote> = emptyList(),
    val risks: List<RadarNote> = emptyList(),
    val accounts: List<RadarAccount> = emptyList(),
    @SerialName("rating_buckets") val ratingBuckets: List<RadarBucket> = emptyList(),
    @SerialName("position_count") val positionCount: Int = 0,
    @SerialName("covered_position_count") val coveredPositionCount: Int = 0,
    @SerialName("scored_mv_pct") val scoredMvPct: Int = 100,
    @SerialName("index_fund_mv_pct") val indexFundMvPct: Int = 0,
    @SerialName("not_covered_mv_pct") val notCoveredMvPct: Int = 0,
    @SerialName("listed_mv_base") val listedMvBase: Dec? = null,
    @SerialName("base_currency") val baseCurrency: String = "GBP",
    val message: String? = null,
)

@Serializable
data class NewsItem(
    val id: Int = 0,
    val symbol: String? = null,
    val source: String? = null,
    val title: String = "",
    val url: String? = null,
    val publisher: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    val summary: String? = null,
)

@Serializable
data class NewsGroup(
    val key: String = "",
    val symbol: String? = null,
    val label: String = "",
    @SerialName("company_name") val companyName: String? = null,
    @SerialName("headline_count") val headlineCount: Int = 0,
    val items: List<NewsItem> = emptyList(),
)

@Serializable
data class News(
    val groups: List<NewsGroup> = emptyList(),
    @SerialName("last_synced_at") val lastSyncedAt: String? = null,
    val stale: Boolean = false,
    @SerialName("cached_only") val cachedOnly: Boolean = false,
    val symbols: List<String> = emptyList(),
    val message: String? = null,
)

@Serializable
data class WatchItem(
    val id: Int = 0,
    @SerialName("yahoo_symbol") val yahooSymbol: String = "",
    @SerialName("company_name") val companyName: String? = null,
    val exchange: String? = null,
    val industry: String? = null,
    val currency: String? = null,
    @SerialName("fetch_news") val fetchNews: Boolean = false,
    @SerialName("added_at") val addedAt: String? = null,
    @SerialName("price_at_add") val priceAtAdd: Dec? = null,
    @SerialName("last_price") val lastPrice: Dec? = null,
    @SerialName("change_pct") val changePct: Dec? = null,
    @SerialName("week52_high") val week52High: Dec? = null,
    @SerialName("week52_low") val week52Low: Dec? = null,
    @SerialName("pe_ratio") val peRatio: Dec? = null,
    @SerialName("forward_pe_ratio") val forwardPeRatio: Dec? = null,
    @SerialName("industry_pe_median") val industryPeMedian: Dec? = null,
    @SerialName("industry_pb_median") val industryPbMedian: Dec? = null,
    @SerialName("industry_peer_count") val industryPeerCount: Int = 0,
    @SerialName("pb_ratio") val pbRatio: Dec? = null,
    @SerialName("peg_ratio") val pegRatio: Dec? = null,
    @SerialName("price_to_sales") val priceToSales: Dec? = null,
    @SerialName("revenue_growth_pct") val revenueGrowthPct: Dec? = null,
    val eps: Dec? = null,
    val roe: Dec? = null,
    @SerialName("profit_margin") val profitMargin: Dec? = null,
    @SerialName("debt_to_equity") val debtToEquity: Dec? = null,
    @SerialName("net_cash") val netCash: Dec? = null,
    @SerialName("market_cap") val marketCap: Dec? = null,
    @SerialName("dividend_yield") val dividendYield: Dec? = null,
    @SerialName("quote_type") val quoteType: String? = null,
    @SerialName("data_fetched_at") val dataFetchedAt: String? = null,
)

@Serializable
data class Watchlist(val id: Int = 0, val name: String = "", val items: List<WatchItem> = emptyList())

@Serializable
data class WatchCache(@SerialName("all_fresh") val allFresh: Boolean = false, @SerialName("cache_hours") val cacheHours: Int = 2)

@Serializable
data class Watchlists(
    val watchlists: List<Watchlist> = emptyList(),
    @SerialName("max_watchlists") val maxWatchlists: Int = 5,
    @SerialName("max_items_per_watchlist") val maxItemsPerWatchlist: Int = 30,
    @SerialName("watchlist_limits_unlimited") val limitsUnlimited: Boolean = false,
    val cache: WatchCache = WatchCache(),
)

@Serializable data class WatchlistCreate(val name: String)
@Serializable data class WatchItemCreate(
    @SerialName("yahoo_symbol") val yahooSymbol: String, @SerialName("company_name") val companyName: String?,
    val exchange: String?, @SerialName("fetch_news") val fetchNews: Boolean,
)
@Serializable data class WatchItemPatch(@SerialName("fetch_news") val fetchNews: Boolean)

@Serializable
data class SymbolHit(val symbol: String = "", val name: String? = null, val exchange: String? = null, val currency: String? = null, val type: String? = null)

@Serializable
data class SymbolQuote(
    @SerialName("normalized_symbol") val normalizedSymbol: String? = null,
    @SerialName("last_price") val lastPrice: Dec? = null,
    val currency: String? = null,
)

/** One row of GET /portfolio/manual (listed lots and non-listed assets the user entered by hand). */
@Serializable
data class ManualHoldingOut(
    val id: Int = 0,
    @SerialName("asset_kind") val assetKind: String = "listed",
    val symbol: String? = null,
    val label: String? = null,
    @SerialName("broker_name") val brokerName: String? = null,
    @SerialName("account_kind") val accountKind: String? = null,
    val quantity: Dec? = null,
    val currency: String? = null,
    val notes: String? = null,
    @SerialName("home_value") val homeValue: Dec? = null,
    @SerialName("mortgage_balance") val mortgageBalance: Dec? = null,
    @SerialName("cash_balance") val cashBalance: Dec? = null,
    @SerialName("other_value") val otherValue: Dec? = null,
    @SerialName("purchase_date") val purchaseDate: String? = null,
    @SerialName("cost_base_gbp") val costBaseGbp: Dec? = null,
    @SerialName("sold_out_at") val soldOutAt: String? = null,
    @SerialName("opened_date") val openedDate: String? = null,
    @SerialName("opening_value_gbp") val openingValueGbp: Dec? = null,
    @SerialName("exit_date") val exitDate: String? = null,
    @SerialName("exit_value_gbp") val exitValueGbp: Dec? = null,
    @SerialName("show_on_wealth_chart") val showOnWealthChart: Boolean? = null,
    @SerialName("snapshot_count") val snapshotCount: Int? = null,
    @SerialName("chart_eligible") val chartEligible: Boolean? = null,
)

@Serializable
data class T212Account(val configured: Boolean = false, @SerialName("needs_reconnect") val needsReconnect: Boolean = false, @SerialName("last_error") val lastError: String? = null)

@Serializable
data class SyncStatus(
    @SerialName("t212_configured") val t212Configured: Boolean = false,
    @SerialName("t212_needs_reconnect") val t212NeedsReconnect: Boolean = false,
    val accounts: Map<String, T212Account> = emptyMap(),
)

@Serializable
data class SnaptradeStatus(
    @SerialName("snaptrade_configured") val configured: Boolean = false,
    @SerialName("snaptrade_needs_reconnect") val needsReconnect: Boolean = false,
    @SerialName("snaptrade_needs_broker_link") val needsBrokerLink: Boolean = false,
    @SerialName("snaptrade_auth_failed") val authFailed: Boolean = false,
    @SerialName("snaptrade_disabled") val disabled: List<SnaptradeDisabled> = emptyList(),
    @SerialName("snaptrade_connections_count") val connections: Int = 0,
    @SerialName("snaptrade_active_connections_count") val activeConnections: Int = 0,
)

@Serializable
data class SnaptradeDisabled(val id: String = "", @SerialName("broker_name") val brokerName: String? = null)

@Serializable
data class SnaptradeConnection(val id: String = "", val disabled: Boolean = false, @SerialName("broker_name") val brokerName: String? = null, val type: String? = null)

@Serializable data class PortalRequest(@SerialName("reconnect_authorization_id") val reconnectAuthorizationId: String? = null)
@Serializable data class PortalResponse(@SerialName("redirect_uri") val redirectUri: String? = null)

@Serializable
data class T212Running(@SerialName("t212_manual_in_progress") val inProgress: Boolean = false, @SerialName("active_sync_log_id") val activeSyncLogId: Int? = null)

@Serializable
data class SnaptradeRunning(@SerialName("snaptrade_manual_in_progress") val inProgress: Boolean = false, @SerialName("active_sync_log_id") val activeSyncLogId: Int? = null)

/**
 * Only the non-secret fields of GET /portfolio/credentials (which also carries masked key values that are
 * deliberately never modelled). Used for the read-only "Connections" screen.
 */
@Serializable
data class CredentialFlags(
    @SerialName("t212_invest_configured") val t212Invest: Boolean = false,
    @SerialName("t212_isa_configured") val t212Isa: Boolean = false,
    @SerialName("t212_sipp_configured") val t212Sipp: Boolean = false,
    @SerialName("gemini_configured") val gemini: Boolean = false,
    @SerialName("openai_configured") val openai: Boolean = false,
    @SerialName("snaptrade_configured") val snaptrade: Boolean = false,
    @SerialName("ai_provider") val aiProvider: String? = null,
    @SerialName("openai_agent_mode") val openaiAgentMode: String? = null,
)

/** POST /monzo/sync: the status plus what was synced; `sync` is null while the user still has to approve access in the Monzo app. */
@Serializable
data class MonzoSyncResult(
    @SerialName("monzo_configured") val configured: Boolean = false,
    val status: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("last_synced_at") val lastSyncedAt: String? = null,
    @SerialName("skipped_count") val skippedCount: Int = 0,
    @SerialName("balance_rows") val balanceRows: Int = 0,
    val sync: MonzoSyncCounts? = null,
)

@Serializable data class MonzoSyncCounts(val accounts: Int = 0, val pots: Int = 0)
@Serializable data class MonzoRefreshResult(val refreshed: Boolean = false)

@Serializable
data class ReplacePasswordRequest(
    val username: String,
    @SerialName("current_password") val currentPassword: String,
    @SerialName("new_password") val newPassword: String,
    @SerialName("new_password_confirm") val newPasswordConfirm: String,
)

@Serializable
data class QuotaPart(@SerialName("used_in_window") val used: Int = 0, val remaining: Int = 0, @SerialName("rate_limit_allows") val rateLimitAllows: Boolean = true)

@Serializable
data class Quota(@SerialName("max_per_24h") val maxPer24h: Int = 3, val t212: QuotaPart = QuotaPart(), val snaptrade: QuotaPart = QuotaPart())

@Serializable
data class SyncLog(
    val id: Int = 0,
    val kind: String = "",
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("finished_at") val finishedAt: String? = null,
    val success: Boolean = false,
    @SerialName("error_message") val errorMessage: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ManualSyncRequest(@EncodeDefault @SerialName("order_history_full_refresh") val orderHistoryFullRefresh: Boolean = false)

@Serializable
data class SyncAccepted(@SerialName("sync_log_id") val syncLogId: Int? = null, val detail: String? = null)

@Serializable
data class RunningState(val running: Boolean = false, @SerialName("sync_log_id") val syncLogId: Int? = null)

@Serializable
data class ErrorBody(val detail: JsonElement? = null)

// ---------- Growth, benchmarks, dividends ----------

@Serializable
data class GrowthBroker(
    @SerialName("broker_label") val brokerLabel: String = "",
    @SerialName("listed_equity_mv_end_base") val listedEquityMvEndBase: Dec? = null,
    @SerialName("invested_capital_end_base") val investedCapitalEndBase: Dec? = null,
)

@Serializable
data class PurchaseEvent(val ticker: String = "", val label: String? = null, val source: String = "")

@Serializable
data class GrowthPeriod(
    val label: String = "",
    @SerialName("period_start") val periodStart: String? = null,
    @SerialName("capital_gain_base") val capitalGainBase: Dec? = null,
    @SerialName("price_gain_base") val priceGainBase: Dec? = null,
    @SerialName("interaction_gain_base") val interactionGainBase: Dec? = null,
    @SerialName("income_base") val incomeBase: Dec? = null,
    @SerialName("currency_gain_base") val currencyGainBase: Dec? = null,
    @SerialName("total_growth_base") val totalGrowthBase: Dec? = null,
    @SerialName("listed_equity_mv_end_base") val listedEquityMvEndBase: Dec? = null,
    @SerialName("invested_capital_end_base") val investedCapitalEndBase: Dec? = null,
    @SerialName("purchase_events") val purchaseEvents: List<PurchaseEvent> = emptyList(),
    val brokers: List<GrowthBroker> = emptyList(),
)

@Serializable
data class EquityDailyPoint(
    @SerialName("as_of") val asOf: String = "",
    @SerialName("listed_equity_mv_end_base") val listedEquityMvEndBase: Dec? = null,
    @SerialName("invested_capital_end_base") val investedCapitalEndBase: Dec? = null,
    val brokers: List<GrowthBroker> = emptyList(),
)

@Serializable
data class Growth(
    @SerialName("base_currency") val baseCurrency: String = "GBP",
    val granularity: String = "monthly",
    val periods: List<GrowthPeriod> = emptyList(),
    val note: String? = null,
    val compact: Boolean = false,
    @SerialName("equity_daily") val equityDaily: List<EquityDailyPoint>? = null,
)

@Serializable
data class BenchmarkPoint(
    val date: String = "",
    @SerialName("portfolio_index") val portfolioIndex: Double? = null,
    @SerialName("ftse100_index") val ftse100Index: Double? = null,
    @SerialName("sp100_index") val sp100Index: Double? = null,
)

@Serializable
data class Benchmarks(
    val range: String = "month",
    @SerialName("base_currency") val baseCurrency: String = "GBP",
    @SerialName("portfolio_return_pct") val portfolioReturnPct: Dec? = null,
    @SerialName("ftse100_return_pct") val ftse100ReturnPct: Dec? = null,
    @SerialName("sp100_return_pct") val sp100ReturnPct: Dec? = null,
    @SerialName("period_total_pnl_base") val periodTotalPnlBase: Dec? = null,
    @SerialName("period_price_pnl_base") val periodPricePnlBase: Dec? = null,
    @SerialName("period_fx_pnl_base") val periodFxPnlBase: Dec? = null,
    @SerialName("period_cross_pnl_base") val periodCrossPnlBase: Dec? = null,
    val series: List<BenchmarkPoint> = emptyList(),
    @SerialName("empty_portfolio") val emptyPortfolio: Boolean = false,
)

@Serializable
data class DividendLayer(val ticker: String = "", val layer: String = "actual", @SerialName("amount_base") val amountBase: Dec? = null)

@Serializable
data class DividendPoint(
    val label: String = "",
    val kind: String = "historical",
    @SerialName("total_base") val totalBase: Dec? = null,
    @SerialName("growth_pct_prior") val growthPctPrior: Dec? = null,
    @SerialName("forecast_zone") val forecastZone: Boolean = false,
    val layers: List<DividendLayer> = emptyList(),
)

@Serializable
data class Dividends(
    @SerialName("base_currency") val baseCurrency: String = "GBP",
    val granularity: String = "monthly",
    @SerialName("forecast_method") val forecastMethod: String? = null,
    val note: String? = null,
    val series: List<DividendPoint> = emptyList(),
    val symbols: List<String> = emptyList(),
)

// ---------- Monzo, corporate actions, ticker maps ----------

@Serializable
data class MonzoStatus(
    @SerialName("monzo_configured") val configured: Boolean = false,
    val status: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("last_synced_at") val lastSyncedAt: String? = null,
    @SerialName("skipped_count") val skippedCount: Int = 0,
    @SerialName("balance_rows") val balanceRows: Int = 0,
)

/** GET /lightyear/status. Read-only broker: linking happens on the web, so there is no "configured" flag, only connected/needs_reconnect. */
@Serializable
data class LightyearManualSync(
    @SerialName("max_per_24h") val maxPer24h: Int = 3,
    @SerialName("used_in_window") val usedInWindow: Int = 0,
    val remaining: Int = 3,
)

@Serializable
data class LightyearStatus(
    val connected: Boolean = false,
    val status: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("last_synced_at") val lastSyncedAt: String? = null,
    @SerialName("holdings_count") val holdingsCount: Int = 0,
    @SerialName("balance_rows") val balanceRows: Int = 0,
    @SerialName("manual_sync") val manualSync: LightyearManualSync? = null,
)

/** What a Lightyear sync wrote. Fills, dividends and interest are optional in the server payload. */
@Serializable
data class LightyearSyncCounts(
    val accounts: Int = 0,
    val holdings: Int = 0,
    val balances: Int = 0,
    val fills: Int? = null,
    val dividends: Int? = null,
    val interest: Int? = null,
    val errors: List<String>? = null,
)

/** POST /lightyear/sync: the status payload plus `sync`. */
@Serializable
data class LightyearSyncResult(
    val connected: Boolean = false,
    val status: String? = null,
    @SerialName("last_error") val lastError: String? = null,
    @SerialName("last_synced_at") val lastSyncedAt: String? = null,
    @SerialName("holdings_count") val holdingsCount: Int = 0,
    @SerialName("balance_rows") val balanceRows: Int = 0,
    @SerialName("manual_sync") val manualSync: LightyearManualSync? = null,
    val sync: LightyearSyncCounts? = null,
)

@Serializable
data class CorporateAction(
    val id: Int = 0,
    val status: String = "pending",
    @SerialName("action_type") val actionType: String = "",
    val ticker: String = "",
    val details: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class CorporateActionResolve(val status: String)

@Serializable
data class TickerAttention(
    @SerialName("source_key") val sourceKey: String = "",
    @SerialName("broker_ticker") val brokerTicker: String? = null,
    @SerialName("yahoo_symbol") val yahooSymbol: String? = null,
    @SerialName("has_user_map") val hasUserMap: Boolean = false,
)

@Serializable
data class TickerMaps(@SerialName("attention_items") val attentionItems: List<TickerAttention> = emptyList())

// ---------- AI ----------

@Serializable
data class AiMessage(val role: String, val content: String)

@Serializable
data class AiRequest(
    val prompt: String,
    @SerialName("use_online_augmentation") val useOnlineAugmentation: Boolean = false,
    @SerialName("conversation_history") val conversationHistory: List<AiMessage> = emptyList(),
)

@Serializable
data class AiResponse(
    val text: String = "",
    val disclaimer: String? = null,
    @SerialName("augmentation_warning") val augmentationWarning: String? = null,
    @SerialName("suggest_online_augmentation") val suggestOnlineAugmentation: Boolean = false,
)

// ---------- Watchlist refresh result, AI key status ----------

/** Reply of POST /pulse/watchlists/refresh. It is a summary, not a watchlist. */
@Serializable
data class WatchlistRefresh(
    val refreshed: Int = 0,
    val skipped: Int = 0,
    val errors: List<String> = emptyList(),
    @SerialName("cache_hours") val cacheHours: Int = 2,
    @SerialName("all_fresh") val allFresh: Boolean = false,
)

/**
 * Only the three non-secret fields of GET /portfolio/credentials. The same response carries masked
 * key values; they are deliberately not modelled, so they are dropped at parse time and never stored.
 */
@Serializable
data class AiCredentialsStatus(
    @SerialName("gemini_configured") val geminiConfigured: Boolean = false,
    @SerialName("openai_configured") val openaiConfigured: Boolean = false,
    @SerialName("ai_provider") val aiProvider: String? = null,
) {
    val provider: String get() = if (aiProvider.equals("openai", ignoreCase = true)) "openai" else "gemini"
    val providerLabel: String get() = if (provider == "openai") "OpenAI" else "Gemini"
    /** Same rule as the web: the configured flag of the selected provider. */
    val ready: Boolean get() = if (provider == "openai") openaiConfigured else geminiConfigured
}

// ---------- Holdings rollups (GET /portfolio/holdings-rollups) ----------

@Serializable
data class DividendByCurrency(val currency: String = "", val amount: Dec? = null)

/** One broker account's local-history totals (fills, fees, payouts, XIRR). */
@Serializable
data class RollupAccount(
    val source: String = "",
    @SerialName("account_ref") val accountRef: String = "",
    @SerialName("display_label") val displayLabel: String? = null,
    @SerialName("fill_row_count") val fillRowCount: Int = 0,
    @SerialName("realised_gain_base_sum") val realisedGainBaseSum: Dec? = null,
    @SerialName("dividend_payout_count") val dividendPayoutCount: Int = 0,
    @SerialName("dividend_payout_base_sum") val dividendPayoutBaseSum: Dec? = null,
    @SerialName("interest_on_cash_base_sum") val interestOnCashBaseSum: Dec? = null,
    @SerialName("combined_broker_payout_base_sum") val combinedBrokerPayoutBaseSum: Dec? = null,
    @SerialName("unrealised_pnl_base_sum") val unrealisedPnlBaseSum: Dec? = null,
    @SerialName("listed_investments_mv_base_sum") val listedInvestmentsMvBaseSum: Dec? = null,
    @SerialName("xirr_annual") val xirrAnnual: Dec? = null,
    @SerialName("xirr_note") val xirrNote: String? = null,
    @SerialName("fill_tax_base_sum") val fillTaxBaseSum: Dec? = null,
    @SerialName("fill_fx_fees_base_sum") val fillFxFeesBaseSum: Dec? = null,
    @SerialName("fill_broker_fees_base_sum") val fillBrokerFeesBaseSum: Dec? = null,
)

/** One instrument inside an account: open, reduced, or closed history. `exposure` is open_full, open_partial or closed_history. */
@Serializable
data class RollupLine(
    val source: String = "",
    @SerialName("account_ref") val accountRef: String = "",
    @SerialName("broker_ticker") val brokerTicker: String? = null,
    @SerialName("yahoo_ticker") val yahooTicker: String? = null,
    @SerialName("display_ticker") val displayTicker: String? = null,
    @SerialName("open_quantity") val openQuantity: Dec? = null,
    val exposure: String = "",
    @SerialName("buy_fill_qty") val buyFillQty: Dec? = null,
    @SerialName("sell_fill_qty") val sellFillQty: Dec? = null,
    @SerialName("fill_row_count") val fillRowCount: Int = 0,
    @SerialName("fifo_realised_base") val fifoRealisedBase: Dec? = null,
    @SerialName("fill_tax_base_sum") val fillTaxBaseSum: Dec? = null,
    @SerialName("fill_fx_fees_base_sum") val fillFxFeesBaseSum: Dec? = null,
    @SerialName("fill_broker_fees_base_sum") val fillBrokerFeesBaseSum: Dec? = null,
    @SerialName("instrument_name") val instrumentName: String? = null,
    @SerialName("dividend_payout_count") val dividendPayoutCount: Int = 0,
    @SerialName("dividends_by_currency") val dividendsByCurrency: List<DividendByCurrency> = emptyList(),
    @SerialName("dividend_payout_base_sum") val dividendPayoutBaseSum: Dec? = null,
)

@Serializable
data class Rollups(val lines: List<RollupLine> = emptyList(), val accounts: List<RollupAccount> = emptyList())

@Serializable
data class TickerMapUpsert(@SerialName("source_key") val sourceKey: String, @SerialName("yahoo_symbol") val yahooSymbol: String)

// ---------- Manual wealth over time ----------

@Serializable
data class WealthSnapshot(@SerialName("as_of") val asOf: String = "", @SerialName("value_gbp") val valueGbp: Dec? = null, val source: String = "")

@Serializable
data class WealthAsset(
    @SerialName("manual_holding_id") val manualHoldingId: Int = 0,
    val label: String = "",
    @SerialName("asset_kind") val assetKind: String = "",
    @SerialName("show_on_wealth_chart") val showOnWealthChart: Boolean = true,
    @SerialName("snapshot_count") val snapshotCount: Int = 0,
    @SerialName("chart_eligible") val chartEligible: Boolean = false,
    val exited: Boolean = false,
    val snapshots: List<WealthSnapshot> = emptyList(),
)

@Serializable
data class ManualWealthSeries(
    @SerialName("base_currency") val baseCurrency: String = "GBP",
    @SerialName("min_snapshots_for_chart") val minSnapshotsForChart: Int = 5,
    @SerialName("min_hold_days_for_chart") val minHoldDaysForChart: Int = 365,
    val assets: List<WealthAsset> = emptyList(),
)


// ---- Property (Beta): GET/POST /property, /property/calculate, /property/lookup/{postcode}, /property/{id}/sync-dashboard ----

/** One tracked home. Every field is sent even when equal to its default here: the server has different defaults (e.g. deposit 60000). `id` is null when creating (the server assigns home_1..home_3). Money fields are plain JSON numbers on the server. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PropertyItem(
    val id: String? = null,
    @EncodeDefault val name: String = "",
    val postcode: String = "",
    @EncodeDefault @SerialName("address_line") val addressLine: String = "",
    val uprn: String? = null,
    @EncodeDefault @SerialName("property_type") val propertyType: String = "semi-detached",
    @EncodeDefault @SerialName("purchase_price") val purchasePrice: Double = 0.0,
    /** "YYYY-MM". */
    @EncodeDefault @SerialName("purchase_date") val purchaseDate: String = "",
    @EncodeDefault val deposit: Double = 0.0,
    @EncodeDefault @SerialName("mortgage_term_years") val mortgageTermYears: Int = 25,
    @EncodeDefault @SerialName("annual_interest_rate") val annualInterestRate: Double = 4.5,
    @EncodeDefault @SerialName("monthly_overpayment") val monthlyOverpayment: Double = 0.0,
    @EncodeDefault @SerialName("is_interest_only") val isInterestOnly: Boolean = false,
    @SerialName("chimnie_api_key") val chimnieApiKey: String? = null,
    /** The user's own current valuation in GBP, or null when the area estimate (UK HPI) is used. Never encoded from here: the save body is built by `PropertyRules.savePayload`, which always sends it (number or explicit null). */
    @SerialName("valuation_override") val valuationOverride: Double? = null,
    /** When [valuationOverride] was set (ISO timestamp); read-only, never sent. */
    @SerialName("valuation_override_at") val valuationOverrideAt: String? = null,
)

/**
 * The body of POST /api/property. The server treats an ABSENT `valuation_override` as "leave unchanged", so the app always sends it:
 * a positive number sets the user's own valuation, JSON `null` clears it (back to the area estimate). `AppJson` has `explicitNulls = false`,
 * which would drop a null class property, so the object is built here and the key is added by hand.
 */
object PropertyPayload {
    fun of(p: PropertyItem): JsonObject {
        val base = AppJson.encodeToJsonElement(PropertyItem.serializer(), p).jsonObject
        return JsonObject(base - "valuation_override" - "valuation_override_at" + ("valuation_override" to (p.valuationOverride?.let { JsonPrimitive(it) } ?: JsonNull)))
    }
}

@Serializable
data class PropertyList(
    @SerialName("active_property_id") val activePropertyId: String? = null,
    val properties: List<PropertyItem> = emptyList(),
)

@Serializable data class PropertyActiveRequest(@SerialName("active_property_id") val activePropertyId: String)
@Serializable data class PropertyCalcRequest(@SerialName("property_id") val propertyId: String? = null)

@Serializable
data class PropertyLocation(val district: String = "", val region: String = "", @SerialName("gss_code") val gssCode: String = "", val postcode: String = "")

@Serializable
data class PropertyHpiMeta(
    @SerialName("region_name") val regionName: String = "",
    @SerialName("latest_month") val latestMonth: String? = null,
    @SerialName("latest_hpi") val latestHpi: Double? = null,
    @SerialName("earliest_month") val earliestMonth: String? = null,
)

@Serializable
data class PropertySale(
    val price: Double = 0.0, val date: String = "", @SerialName("property_type") val propertyType: String? = null,
    val tenure: String? = null, @SerialName("new_build") val newBuild: Boolean = false,
)

@Serializable
data class PropertySalesRecord(
    @SerialName("has_record") val hasRecord: Boolean = false,
    @SerialName("matched_address") val matchedAddress: String? = null,
    @SerialName("last_sold_price") val lastSoldPrice: Double? = null,
    @SerialName("last_sold_date") val lastSoldDate: String? = null,
    @SerialName("property_type") val propertyType: String? = null,
    val tenure: String? = null,
    @SerialName("new_build") val newBuild: Boolean = false,
    @SerialName("capital_growth_since_last_sale") val capitalGrowthSinceLastSale: Double? = null,
    @SerialName("capital_growth_since_last_sale_pct") val capitalGrowthSinceLastSalePct: Double? = null,
    @SerialName("sales_history") val salesHistory: List<PropertySale> = emptyList(),
)

@Serializable
data class PropertySummary(
    @SerialName("purchase_price") val purchasePrice: Double = 0.0,
    @SerialName("purchase_date") val purchaseDate: String = "",
    val deposit: Double = 0.0,
    @SerialName("initial_loan") val initialLoan: Double = 0.0,
    @SerialName("current_valuation") val currentValuation: Double = 0.0,
    @SerialName("valuation_source") val valuationSource: String = "",
    @SerialName("valuation_change_gbp") val valuationChangeGbp: Double = 0.0,
    @SerialName("valuation_change_pct") val valuationChangePct: Double = 0.0,
    @SerialName("current_mortgage_balance") val currentMortgageBalance: Double = 0.0,
    @SerialName("principal_paid_off") val principalPaidOff: Double = 0.0,
    @SerialName("interest_paid_to_date") val interestPaidToDate: Double = 0.0,
    @SerialName("current_equity") val currentEquity: Double = 0.0,
    @SerialName("net_equity_gain") val netEquityGain: Double = 0.0,
    @SerialName("current_ltv") val currentLtv: Double = 0.0,
    @SerialName("initial_ltv") val initialLtv: Double = 0.0,
    @SerialName("monthly_payment") val monthlyPayment: Double = 0.0,
    @SerialName("monthly_overpayment") val monthlyOverpayment: Double = 0.0,
    @SerialName("total_monthly_payment") val totalMonthlyPayment: Double = 0.0,
    @SerialName("months_elapsed") val monthsElapsed: Int = 0,
    @SerialName("months_remaining") val monthsRemaining: Int = 0,
)

@Serializable
data class PropertyBreakdown(
    @SerialName("capital_growth") val capitalGrowth: Double = 0.0,
    @SerialName("principal_reduction") val principalReduction: Double = 0.0,
    @SerialName("initial_deposit") val initialDeposit: Double = 0.0,
    @SerialName("interest_paid") val interestPaid: Double = 0.0,
)

@Serializable data class PropertyMilestone(val threshold: Int = 0, val name: String = "", val achieved: Boolean = false)
@Serializable data class PropertyNextMilestone(val name: String = "", val threshold: Int = 0, @SerialName("reduction_needed_gbp") val reductionNeededGbp: Double = 0.0)
@Serializable data class PropertyMilestones(val all: List<PropertyMilestone> = emptyList(), val next: PropertyNextMilestone? = null)

@Serializable
data class PropertyPoint(
    val date: String = "", val valuation: Double = 0.0,
    @SerialName("mortgage_balance") val mortgageBalance: Double = 0.0, val equity: Double = 0.0, val ltv: Double = 0.0,
)

@Serializable
data class PropertyOverpaymentStep(
    val date: String = "", val valuation: Double = 0.0,
    @SerialName("standard_balance") val standardBalance: Double = 0.0, @SerialName("overpaid_balance") val overpaidBalance: Double = 0.0,
    @SerialName("standard_equity") val standardEquity: Double = 0.0, @SerialName("overpaid_equity") val overpaidEquity: Double = 0.0,
)

@Serializable
data class PropertyOverpaymentImpact(
    @SerialName("effective_overpayment") val effectiveOverpayment: Double = 0.0,
    @SerialName("standard_months_to_payoff") val standardMonthsToPayoff: Int = 0,
    @SerialName("standard_payoff_date") val standardPayoffDate: String = "N/A",
    @SerialName("overpayment_months_to_payoff") val overpaymentMonthsToPayoff: Int = 0,
    @SerialName("overpayment_payoff_date") val overpaymentPayoffDate: String = "N/A",
    @SerialName("months_saved") val monthsSaved: Int = 0,
    @SerialName("years_saved") val yearsSaved: Int = 0,
    @SerialName("remaining_months_saved") val remainingMonthsSaved: Int = 0,
    @SerialName("interest_saved") val interestSaved: Double = 0.0,
    val timeline: List<PropertyOverpaymentStep> = emptyList(),
)

@Serializable
data class PropertyResults(
    val summary: PropertySummary = PropertySummary(),
    val breakdown: PropertyBreakdown = PropertyBreakdown(),
    val milestones: PropertyMilestones = PropertyMilestones(),
    @SerialName("time_series") val timeSeries: List<PropertyPoint> = emptyList(),
    val projections: List<PropertyPoint> = emptyList(),
    @SerialName("overpayment_impact") val overpaymentImpact: PropertyOverpaymentImpact? = null,
)

@Serializable
data class PropertyPortfolioItem(
    val id: String = "", val name: String = "", val postcode: String = "", val uprn: String? = null,
    val valuation: Double = 0.0, val mortgage: Double = 0.0, val equity: Double = 0.0, val ltv: Double = 0.0,
)

@Serializable
data class PropertyPortfolio(
    @SerialName("property_count") val propertyCount: Int = 0,
    @SerialName("max_properties") val maxProperties: Int = 3,
    @SerialName("total_valuation") val totalValuation: Double = 0.0,
    @SerialName("total_mortgage") val totalMortgage: Double = 0.0,
    @SerialName("total_equity") val totalEquity: Double = 0.0,
    @SerialName("portfolio_ltv") val portfolioLtv: Double = 0.0,
    val items: List<PropertyPortfolioItem> = emptyList(),
)

/** POST /property/calculate. With no tracked homes `hasProperties` is false and property/results are null. */
@Serializable
data class PropertyCalc(
    val success: Boolean = true,
    @SerialName("has_properties") val hasProperties: Boolean = false,
    @SerialName("active_property_id") val activePropertyId: String? = null,
    val property: PropertyItem? = null,
    val location: PropertyLocation? = null,
    @SerialName("hpi_meta") val hpiMeta: PropertyHpiMeta? = null,
    @SerialName("sales_record") val salesRecord: PropertySalesRecord? = null,
    val results: PropertyResults? = null,
    val portfolio: PropertyPortfolio = PropertyPortfolio(),
)

/** One Land Registry address entry from the postcode lookup (keyed by address text in `property_details`). */
@Serializable
data class PropertyAddressDetail(
    val address: String = "", val paon: String? = null, val saon: String? = null, val street: String? = null,
    @SerialName("last_sold_price") val lastSoldPrice: Double? = null,
    @SerialName("last_sold_date") val lastSoldDate: String? = null,
    @SerialName("property_type") val propertyType: String? = null,
    val tenure: String? = null,
    @SerialName("new_build") val newBuild: Boolean = false,
    @SerialName("sales_history") val salesHistory: List<PropertySale> = emptyList(),
)

@Serializable data class PropertyDistrictInfo(val district: String? = null, val region: String? = null, @SerialName("uprn_count") val uprnCount: Int = 0)

@Serializable
data class PropertyLookup(
    val success: Boolean = false, val error: String? = null, val postcode: String = "",
    val addresses: List<String> = emptyList(),
    @SerialName("property_details") val propertyDetails: Map<String, PropertyAddressDetail> = emptyMap(),
    val uprns: List<String> = emptyList(),
    @SerialName("district_info") val districtInfo: PropertyDistrictInfo? = null,
)

@Serializable
data class PropertyDashboardSync(
    val success: Boolean = true, val message: String = "", @SerialName("property_id") val propertyId: String = "",
    val valuation: Double = 0.0, @SerialName("mortgage_balance") val mortgageBalance: Double = 0.0, @SerialName("net_equity") val netEquity: Double = 0.0,
)

/** POST /property/active. */
@Serializable data class PropertyActiveResult(val success: Boolean = true, @SerialName("active_property_id") val activePropertyId: String? = null)
