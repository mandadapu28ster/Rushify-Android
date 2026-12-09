package com.rushify.mobile.ui

import com.rushify.mobile.data.ApiError
import com.rushify.mobile.data.PropertyAddressDetail
import com.rushify.mobile.data.PropertyBreakdown
import com.rushify.mobile.data.PropertyCalc
import com.rushify.mobile.data.PropertyItem
import com.rushify.mobile.data.PropertyLookup
import com.rushify.mobile.data.PropertyPoint
import com.rushify.mobile.data.PropertyResults
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pure rules for the Property (Beta) screens, mirroring the web page (PropertyPage.tsx) and the server limits (routers/property.py). */
object PropertyRules {
    const val MAX_PROPERTIES = 3
    const val MIN_PRICE = 1000.0
    const val MIN_TERM = 1
    const val MAX_TERM = 40
    const val MAX_RATE = 25.0
    const val DEFAULT_OVERPAYMENT = 200.0
    val OVERPAYMENT_PRESETS = listOf(50, 100, 200, 500)
    const val FORBIDDEN = "Property Beta is not enabled for your account."
    const val CAP_MESSAGE = "Maximum 3 homes reached. Remove a home to add another."
    const val LOOKUP_LIMITED = "Too many lookups. Please slow down."
    const val BAD_POSTCODE = "Enter a valid UK postcode, for example OX11 6GS."

    /** Property types accepted by the HPI sub-index, as (server value, label). */
    val TYPES = listOf(
        "detached" to "Detached", "semi-detached" to "Semi-detached", "terraced" to "Terraced", "flat" to "Flat", "all" to "Regional index",
    )

    /** The Property entry is shown only when /auth/me says so (the server already counts admins as enabled). */
    fun visible(propertyBetaEnabled: Boolean) = propertyBetaEnabled

    fun canAdd(count: Int) = count < MAX_PROPERTIES
    fun addLabel(count: Int) = "Add Home (${max(count, 1)}/$MAX_PROPERTIES)"
    fun nextName(count: Int) = "Home ${count + 1}"

    private val POSTCODE = Regex("^(?:[A-Z]{1,2}[0-9][A-Z0-9]?[0-9][A-Z]{2}|GIR0AA)$")
    fun compactPostcode(s: String) = s.filterNot { it.isWhitespace() }.uppercase(Locale.UK)
    fun isValidPostcode(s: String) = POSTCODE.matches(compactPostcode(s))

    /** "ox116gs" becomes "OX11 6GS". Anything too short to split is just upper-cased. */
    fun formatPostcode(s: String): String {
        val c = compactPostcode(s)
        return if (c.length > 4) c.dropLast(3) + " " + c.takeLast(3) else c
    }

    /** Valid "YYYY-MM": a real month, not in the future, not before 1900. */
    fun isValidPurchaseDate(s: String, today: LocalDate = LocalDate.now()): Boolean {
        val m = Regex("^(\\d{4})-(\\d{2})$").matchEntire(s.trim()) ?: return false
        val y = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt()
        if (y < 1900 || mo !in 1..12) return false
        return y < today.year || (y == today.year && mo <= today.monthValue)
    }

    fun parseMoney(s: String): Double? = s.trim().replace(",", "").replace("£", "").toDoubleOrNull()?.takeIf { it.isFinite() }

    // ---- your own valuation ("Current valuation (£)"), same wording as the web page ----
    const val USER_VALUATION_SOURCE = "Your valuation"
    const val HPI_SOURCE = "HM Land Registry UK HPI"
    const val MAX_VALUATION = 1_000_000_000.0
    const val VALUATION_INVALID = "Current valuation must be a positive amount, or leave it empty to use the area estimate."
    const val VALUATION_TOO_BIG = "Current valuation cannot be more than £1,000,000,000."
    const val VALUATION_NOTE_OWN = "Your figure. It is also used for this home on your Holdings page."
    const val VALUATION_NOTE_GENERIC = "Leave empty to use the area estimate (UK House Price Index), or enter your own figure."
    const val USE_ESTIMATE = "Use automatic estimate"
    private val PLAIN_AMOUNT = Regex("^\\d+(\\.\\d+)?$")

    /**
     * Strict parse of the typed valuation: digits with an optional decimal part (a leading "£" and thousands commas are tolerated, as in the other money fields).
     * Anything else ("abc", "1e3", "12d", "0x10", "NaN", "-5", "1.2.3") is null, and so is zero: it never silently becomes 0.
     */
    fun parseValuation(s: String): Double? {
        val t = s.trim().removePrefix("£").trim().replace(",", "")
        if (!PLAIN_AMOUNT.matches(t)) return null
        return t.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
    }

    /** The helper text under the valuation field: [typed] is the field's text, [estimate] the server's current valuation when it is the HPI estimate. */
    fun valuationNote(typed: String, isEdit: Boolean, estimate: Double?, hidden: Boolean = false): String = when {
        typed.isNotBlank() -> VALUATION_NOTE_OWN
        isEdit && estimate != null -> "Area estimate (UK House Price Index): ${if (hidden) Fmt.HIDDEN else PropertyFmt.gbp(estimate)}. Enter your own figure to replace it."
        else -> VALUATION_NOTE_GENERIC
    }

    /** The HPI estimate for the home on screen, or null when the server says the figure is the user's own (or the calculation is missing). */
    fun estimateOf(calc: PropertyCalc?): Double? =
        calc?.results?.summary?.takeIf { it.valuationSource == HPI_SOURCE }?.currentValuation

    /** Everything the form holds, as text, so half-typed values survive. */
    data class Form(
        val id: String? = null,
        val name: String = "",
        val postcode: String = "",
        val addressLine: String = "",
        val uprn: String = "",
        val propertyType: String = "semi-detached",
        val price: String = "300000",
        val date: String = "2022-01",
        val deposit: String = "60000",
        val rate: String = "4.5",
        val term: String = "25",
        val overpay: String = "0",
        val interestOnly: Boolean = false,
        val chimnieKey: String? = null,
        /** The user's own valuation as typed; empty means "use the area estimate". */
        val valuation: String = "",
    ) { val isEdit get() = id != null }

    fun newForm(existingCount: Int) = Form(name = nextName(existingCount), postcode = "")
    fun editForm(p: PropertyItem) = Form(
        id = p.id, name = p.name, postcode = p.postcode, addressLine = p.addressLine, uprn = p.uprn.orEmpty(), propertyType = p.propertyType,
        price = num(p.purchasePrice), date = p.purchaseDate, deposit = num(p.deposit), rate = num(p.annualInterestRate),
        term = p.mortgageTermYears.toString(), overpay = num(p.monthlyOverpayment), interestOnly = p.isInterestOnly, chimnieKey = p.chimnieApiKey,
        valuation = p.valuationOverride?.takeIf { it > 0 }?.let { num(it) }.orEmpty(),
    )

    private fun num(d: Double) = if (d == Math.floor(d) && d < 1e12) d.toLong().toString() else d.toString()

    sealed class Check {
        data class Ok(val item: PropertyItem) : Check()
        /** Field key (name, postcode, price, date, deposit, rate, term, overpay, valuation) to the message shown under it. */
        data class Errors(val byField: Map<String, String>) : Check() { val first get() = byField.values.first() }
    }

    /** Same limits as the server (price >= 1000, term 1-40, rate 0-25, overpayment >= 0) plus the checks the web gets from its inputs. */
    fun validate(f: Form, today: LocalDate = LocalDate.now()): Check {
        val e = linkedMapOf<String, String>()
        if (f.name.isBlank()) e["name"] = "Give the home a name."
        if (f.postcode.isBlank()) e["postcode"] = "Postcode is required."
        else if (!isValidPostcode(f.postcode)) e["postcode"] = BAD_POSTCODE
        val price = parseMoney(f.price)
        if (price == null) e["price"] = "Enter the purchase price."
        else if (price < MIN_PRICE) e["price"] = "Purchase price must be at least £1,000."
        if (!isValidPurchaseDate(f.date, today)) e["date"] = "Use the format YYYY-MM, for example 2022-01 (not in the future)."
        val dep = parseMoney(f.deposit)
        if (dep == null) e["deposit"] = "Enter the cash deposit (0 if none)."
        else if (dep < 0) e["deposit"] = "Deposit cannot be negative."
        else if (price != null && dep > price) e["deposit"] = "Deposit cannot be more than the purchase price."
        val rate = f.rate.trim().toDoubleOrNull()
        if (rate == null) e["rate"] = "Enter the interest rate."
        else if (rate < 0 || rate > MAX_RATE) e["rate"] = "Interest rate must be between 0 and 25%."
        val term = f.term.trim().toIntOrNull()
        if (term == null) e["term"] = "Enter the mortgage term in whole years."
        else if (term < MIN_TERM || term > MAX_TERM) e["term"] = "Mortgage term must be between 1 and 40 years."
        val over = if (f.overpay.isBlank()) 0.0 else parseMoney(f.overpay)
        if (over == null) e["overpay"] = "Enter the monthly overpayment (0 if none)."
        else if (over < 0) e["overpay"] = "Overpayment cannot be negative."
        var valuation: Double? = null
        if (f.valuation.isNotBlank()) {
            valuation = parseValuation(f.valuation)
            if (valuation == null) e["valuation"] = VALUATION_INVALID
            else if (valuation > MAX_VALUATION) e["valuation"] = VALUATION_TOO_BIG
        }
        if (e.isNotEmpty()) return Check.Errors(e)
        return Check.Ok(
            PropertyItem(
                id = f.id, name = f.name.trim(), postcode = formatPostcode(f.postcode), addressLine = f.addressLine.trim(),
                uprn = f.uprn.trim().ifEmpty { null }, propertyType = f.propertyType.lowercase(Locale.UK),
                purchasePrice = price!!, purchaseDate = f.date.trim(), deposit = dep!!, mortgageTermYears = term!!,
                annualInterestRate = rate!!, monthlyOverpayment = over!!, isInterestOnly = f.interestOnly, chimnieApiKey = f.chimnieKey,
                valuationOverride = valuation,
            ),
        )
    }

    /** Choosing a registered address: remember it, and its sold record when there is one. UPRN is matched by position, as the web does. */
    data class AddressPick(val address: String, val uprn: String?, val sold: PropertyAddressDetail?)
    fun pickAddress(look: PropertyLookup, address: String): AddressPick {
        val d = look.propertyDetails[address]
        val idx = look.addresses.indexOf(address)
        return AddressPick(address, look.uprns.getOrNull(idx), d?.takeIf { (it.lastSoldPrice ?: 0.0) > 0 })
    }

    /** One registered address that matches the filter, with its position in the full lookup list (the UPRN is matched by that position). */
    data class AddressMatch(val index: Int, val text: String)
    data class AddressFilter(val visible: List<AddressMatch>, val totalMatches: Int) {
        val hasMore get() = totalMatches > visible.size
    }
    const val ADDRESS_PAGE = 6

    /**
     * Narrows the registered addresses: every whitespace-separated token of [query] must appear (case-insensitive, any order);
     * an empty query matches everything. Only the first [limit] matches are returned, each with its ORIGINAL index.
     */
    fun filterAddresses(addresses: List<String>, query: String, limit: Int = ADDRESS_PAGE): AddressFilter {
        val tokens = query.trim().lowercase(Locale.UK).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val all = addresses.mapIndexedNotNull { i, a -> if (tokens.all { a.lowercase(Locale.UK).contains(it) }) AddressMatch(i, a) else null }
        return AddressFilter(all.take(limit), all.size)
    }

    fun filterHint(f: AddressFilter): String? = if (f.hasMore) "Showing ${f.visible.size} of ${f.totalMatches}: type a house number or street to narrow" else null
    const val NO_ADDRESS_MATCH = "No address matches"

    /** Picking by position (the same address text can appear twice), UPRN matched by that position. */
    fun pickAt(look: PropertyLookup, index: Int): AddressPick? {
        val address = look.addresses.getOrNull(index) ?: return null
        val d = look.propertyDetails[address]
        return AddressPick(address, look.uprns.getOrNull(index), d?.takeIf { (it.lastSoldPrice ?: 0.0) > 0 })
    }

    /** "Auto-fill from Land Registry": price, 20% deposit, sale month and property type from the staged sold record. */
    fun autoFill(f: Form, s: PropertyAddressDetail): Form {
        var n = f
        s.lastSoldPrice?.takeIf { it > 0 }?.let { n = n.copy(price = num(it), deposit = num((it * 0.2).roundToInt().toDouble())) }
        s.lastSoldDate?.takeIf { it.length >= 7 }?.let { n = n.copy(date = it.substring(0, 7)) }
        s.propertyType?.lowercase(Locale.UK)?.let { t ->
            val mapped = when {
                t == "detached" -> "detached"
                t.contains("semi") -> "semi-detached"
                t.contains("terrace") -> "terraced"
                t.contains("flat") || t.contains("maisonette") -> "flat"
                else -> null
            }
            if (mapped != null) n = n.copy(propertyType = mapped)
        }
        return n
    }

    /** Server and network failures in the words shown on screen. */
    fun message(e: ApiError): String = when {
        isForbidden(e) -> FORBIDDEN
        e is ApiError.RateLimited -> LOOKUP_LIMITED
        e is ApiError.Server && e.code == 422 -> "Invalid UK postcode"
        else -> e.message ?: "Something went wrong."
    }
    fun isForbidden(e: ApiError) = e is ApiError.Locked && (e.message ?: "").contains("Property Beta", ignoreCase = true)
}

/** Number and date formats exactly as the web page prints them. */
object PropertyFmt {
    private val monthYear = DateTimeFormatter.ofPattern("MMM yyyy", Locale.UK)
    private val dayMonthYear = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

    /** "£350,000", "-£1,200"; no pence; null and NaN are "£0". */
    fun gbp(v: Double?): String {
        if (v == null || v.isNaN()) return "£0"
        val r = v.roundToInt().toLong()
        val body = "£" + String.format(Locale.UK, "%,d", Math.abs(r))
        return if (r < 0) "-$body" else body
    }
    fun signedGbp(v: Double?): String = (if ((v ?: 0.0) >= 0) "+" else "") + gbp(v)
    /** One decimal, rounding the exact binary value like the web's toFixed(1) (17.95 is 17.9%). */
    fun pct(v: Double?): String = if (v == null || v.isNaN() || v.isInfinite()) "0.0%" else java.math.BigDecimal(v).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString() + "%"
    fun signedPct(v: Double?): String = (if ((v ?: 0.0) >= 0) "+" else "") + pct(v)

    /** "2022-01" becomes "Jan 2022"; "N/A", blank and unparsable input are returned as the web does. */
    fun yearMonth(s: String?): String {
        if (s.isNullOrBlank() || s == "N/A") return "N/A"
        val p = s.split("-")
        val y = p.getOrNull(0)?.toIntOrNull(); val m = p.getOrNull(1)?.toIntOrNull()
        if (y == null || m == null || m !in 1..12) return s
        return LocalDate.of(y, m, 1).format(monthYear)
    }

    /** "2019-06-14" (or an ISO timestamp) becomes "14 Jun 2019". */
    fun date(s: String?): String {
        if (s.isNullOrBlank()) return "--/--/----"
        return runCatching { LocalDate.parse(s.take(10)).format(dayMonthYear) }.getOrDefault(s)
    }

    fun months(n: Int): String {
        val y = n / 12; val m = n % 12
        return when {
            y > 0 && m > 0 -> "${y}y ${m}m"
            y > 0 -> "${y}y"
            else -> "${m}m"
        }
    }
}

enum class PropertyView(val label: String) { Historical("Historical"), Projection("Projection"), Overpayment("Overpayment") }

/** What the page says about the current LTV. */
fun propertyLtvTier(ltv: Double) = when {
    ltv <= 60 -> "Prime Tier (< 60%)"
    ltv <= 75 -> "Competitive Tier (60-75%)"
    else -> "Standard Tier"
}

/** Equity attribution: each of the four parts as a share (0-100) of their total, as the web's progress bars. */
data class PropertyAttribution(val growth: Double, val principal: Double, val deposit: Double, val interest: Double)
fun propertyAttribution(b: PropertyBreakdown, interestPaid: Double = b.interestPaid): PropertyAttribution {
    val total = (b.capitalGrowth + b.principalReduction + b.initialDeposit + interestPaid).takeIf { it != 0.0 } ?: 1.0
    fun share(v: Double) = min(100.0, max(0.0, v / total * 100.0))
    return PropertyAttribution(share(b.capitalGrowth), share(b.principalReduction), share(b.initialDeposit), share(interestPaid))
}

/** The milestone list for the current LTV: achieved when the LTV is at or below its threshold (as the web recomputes it). */
fun propertyMilestoneAchieved(currentLtv: Double, threshold: Int) = currentLtv <= threshold

/** Client-side overpayment simulation, the same maths as the web page so the amount can change without a request. */
data class OverpaymentSim(
    val standardMonths: Int, val standardPayoffDate: String, val overpaidMonths: Int, val overpaidPayoffDate: String,
    val monthsSaved: Int, val interestSaved: Double, val timeline: List<Step>,
) {
    val yearsSaved get() = monthsSaved / 12
    val remainingMonthsSaved get() = monthsSaved % 12
    data class Step(val date: String, val valuation: Double, val standardBalance: Double, val overpaidBalance: Double, val standardEquity: Double, val overpaidEquity: Double)
}

object PropertySim {
    const val MAX_MONTHS = 480
    private const val GROWTH = 0.03

    fun simulate(r: PropertyResults, annualRatePct: Double, interestOnly: Boolean, overpayment: Double): OverpaymentSim {
        val s = r.summary
        val rate = (if (annualRatePct > 0) annualRatePct else 4.5) / 100 / 12
        val base = if (s.monthlyPayment > 0) s.monthlyPayment else 1000.0
        val growth = (1 + GROWTH).pow(1.0 / 12) - 1
        var (y, m) = (r.timeSeries.lastOrNull()?.date ?: "2024-01").split("-").let { (it[0].toInt()) to (it[1].toInt()) }
        var std = s.currentMortgageBalance; var over = s.currentMortgageBalance; var value = s.currentValuation
        var stdInt = 0.0; var overInt = 0.0
        var stdMonth: Int? = null; var overMonth: Int? = null
        var stdDate = "N/A"; var overDate = "N/A"
        val steps = ArrayList<OverpaymentSim.Step>()
        for (step in 1..MAX_MONTHS) {
            m += 1; if (m > 12) { m = 1; y += 1 }
            val date = "%d-%02d".format(y, m)
            value *= 1 + growth
            if (std > 0) {
                val i = std * rate
                if (!interestOnly) {
                    val p = min(std, max(0.0, base - i))
                    if (p > 0) { std = max(0.0, std - p); stdInt += i } else std = 0.0
                } else stdInt += i
                if (std <= 0 && stdMonth == null) { stdMonth = step; stdDate = date }
            }
            if (over > 0) {
                val i = over * rate
                if (!interestOnly) {
                    val p = min(over, max(0.0, base + overpayment - i))
                    if (p > 0) { over = max(0.0, over - p); overInt += i } else over = 0.0
                } else {
                    overInt += i
                    if (overpayment > 0) over = max(0.0, over - overpayment)
                }
                if (over <= 0 && overMonth == null) { overMonth = step; overDate = date }
            }
            steps += OverpaymentSim.Step(date, value.roundToInt().toDouble(), std.roundToInt().toDouble(), over.roundToInt().toDouble(), max(0.0, value - std).roundToInt().toDouble(), max(0.0, value - over).roundToInt().toDouble())
            if (std <= 0 && over <= 0) break
        }
        val sm = stdMonth ?: MAX_MONTHS; val om = overMonth ?: MAX_MONTHS
        return OverpaymentSim(sm, stdDate, om, overDate, max(0, sm - om), max(0.0, stdInt - overInt), sampled(steps, sm))
    }

    /** Thin the timeline for the chart: up to the standard payoff plus six months, every 2nd or 3rd point when long. */
    fun sampled(steps: List<OverpaymentSim.Step>, standardMonths: Int): List<OverpaymentSim.Step> {
        val sliced = steps.take(min(steps.size, (if (standardMonths > 0) standardMonths else 300) + 6))
        val every = if (sliced.size > 120) 3 else if (sliced.size > 60) 2 else 1
        return sliced.filterIndexed { i, _ -> i % every == 0 }
    }
}

/** What the chart shows for each view, as x labels plus value series. */
data class PropertySeries(val labels: List<String>, val lines: List<Triple<String, List<Float>, Int>>)  // name, values, colour slot 0..2

object PropertyCharts {
    fun fromPoints(points: List<PropertyPoint>, yearMonthLabels: Boolean): PropertySeries = PropertySeries(
        points.map { if (yearMonthLabels) PropertyFmt.yearMonth(it.date) else it.date },
        listOf(Triple("Equity", points.map { it.equity.toFloat() }, 0), Triple("Valuation", points.map { it.valuation.toFloat() }, 1), Triple("Mortgage", points.map { it.mortgageBalance.toFloat() }, 2)),
    )
    fun fromSim(sim: OverpaymentSim): PropertySeries = PropertySeries(
        sim.timeline.map { PropertyFmt.yearMonth(it.date) },
        listOf(
            Triple("Equity with overpayments", sim.timeline.map { it.overpaidEquity.toFloat() }, 0),
            Triple("Equity, standard", sim.timeline.map { it.standardEquity.toFloat() }, 1),
            Triple("Valuation", sim.timeline.map { it.valuation.toFloat() }, 2),
        ),
    )
    fun series(view: PropertyView, calc: PropertyCalc, sim: OverpaymentSim?): PropertySeries? {
        val r = calc.results ?: return null
        return when (view) {
            PropertyView.Historical -> fromPoints(r.timeSeries, false)
            PropertyView.Projection -> fromPoints(r.projections, true)
            PropertyView.Overpayment -> sim?.let { fromSim(it) }
        }
    }
}
