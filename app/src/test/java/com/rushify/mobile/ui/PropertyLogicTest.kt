package com.rushify.mobile.ui

import com.rushify.mobile.data.ApiError
import com.rushify.mobile.data.AppJson
import com.rushify.mobile.data.PropertyAddressDetail
import com.rushify.mobile.data.PropertyBreakdown
import com.rushify.mobile.data.PropertyCalc
import com.rushify.mobile.data.PropertyItem
import com.rushify.mobile.data.PropertyList
import com.rushify.mobile.data.PropertyLookup
import com.rushify.mobile.fixture
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PropertyLogicTest {
    private val today = LocalDate.of(2026, 12, 9)
    private val calc = AppJson.decodeFromString(PropertyCalc.serializer(), fixture("property_calc.json"))
    private val lookup = AppJson.decodeFromString(PropertyLookup.serializer(), fixture("property_lookup.json"))
    private fun ok(f: PropertyRules.Form) = PropertyRules.validate(f, today) as PropertyRules.Check.Ok
    private fun errs(f: PropertyRules.Form) = (PropertyRules.validate(f, today) as PropertyRules.Check.Errors).byField
    private val good = PropertyRules.Form(name = "My Home", postcode = "ox116gs")

    // ---- gate and cap ----
    @Test fun gateFollowsTheServerFlagOnly() { assertTrue(PropertyRules.visible(true)); assertFalse(PropertyRules.visible(false)) }
    @Test fun capIsThreeHomes() {
        assertTrue(PropertyRules.canAdd(0)); assertTrue(PropertyRules.canAdd(2)); assertFalse(PropertyRules.canAdd(3)); assertFalse(PropertyRules.canAdd(4))
        assertEquals("Add Home (2/3)", PropertyRules.addLabel(2)); assertEquals("Add Home (1/3)", PropertyRules.addLabel(0))
        assertEquals("Home 3", PropertyRules.nextName(2))
    }

    // ---- postcode ----
    @Test fun postcodeShapes() {
        listOf("OX11 6GS", "ox116gs", "SW1A 2AA", "M1 1AE", "B33 8TH", "CR2 6XH", "DN55 1PT", "GIR 0AA", " w1a 0ax ").forEach { assertTrue(it, PropertyRules.isValidPostcode(it)) }
        listOf("", "12345", "OX11", "OX11 6G", "OX11 6GSS", "AAAA AAA", "OX11-6GS", "1A 2AA").forEach { assertFalse(it, PropertyRules.isValidPostcode(it)) }
    }
    @Test fun postcodeFormatting() {
        assertEquals("OX11 6GS", PropertyRules.formatPostcode(" ox116gs ")); assertEquals("SW1A 2AA", PropertyRules.formatPostcode("sw1a2aa")); assertEquals("M1 1AE", PropertyRules.formatPostcode("m11ae"))
        assertEquals("AB", PropertyRules.formatPostcode("ab"))
    }

    // ---- purchase date ----
    @Test fun purchaseDateMustBeARealPastMonth() {
        assertTrue(PropertyRules.isValidPurchaseDate("2022-01", today)); assertTrue(PropertyRules.isValidPurchaseDate("2026-12", today)); assertTrue(PropertyRules.isValidPurchaseDate("1900-01", today))
        listOf("2027-01", "2026-13", "2026-00", "2022-1", "22-01", "2022/01", "", "2022-01-14", "1899-12").forEach { assertFalse(it, PropertyRules.isValidPurchaseDate(it, today)) }
    }

    // ---- validation ----
    @Test fun validFormBecomesTheRequestBody() {
        val item = ok(good).item
        assertNull(item.id); assertEquals("OX11 6GS", item.postcode); assertEquals(300000.0, item.purchasePrice, 0.0); assertEquals("2022-01", item.purchaseDate)
        assertEquals(60000.0, item.deposit, 0.0); assertEquals(25, item.mortgageTermYears); assertEquals(4.5, item.annualInterestRate, 0.0); assertEquals(0.0, item.monthlyOverpayment, 0.0)
        assertNull(item.uprn); assertFalse(item.isInterestOnly); assertEquals("semi-detached", item.propertyType)
    }
    @Test fun serverLimitsAreEnforcedBeforeSending() {
        assertEquals(setOf("name", "postcode"), errs(PropertyRules.Form()).keys)
        assertEquals("price", errs(good.copy(price = "999", deposit = "0")).keys.single()); assertEquals(1000.0, ok(good.copy(price = "1000", deposit = "0")).item.purchasePrice, 0.0)
        assertEquals("price", errs(good.copy(price = "")).keys.single()); assertEquals("price", errs(good.copy(price = "abc")).keys.single())
        assertEquals("term", errs(good.copy(term = "0")).keys.single()); assertEquals("term", errs(good.copy(term = "41")).keys.single()); assertEquals("term", errs(good.copy(term = "2.5")).keys.single())
        assertEquals(1, ok(good.copy(term = "1")).item.mortgageTermYears); assertEquals(40, ok(good.copy(term = "40")).item.mortgageTermYears)
        assertEquals("rate", errs(good.copy(rate = "-0.1")).keys.single()); assertEquals("rate", errs(good.copy(rate = "25.1")).keys.single())
        assertEquals(0.0, ok(good.copy(rate = "0")).item.annualInterestRate, 0.0); assertEquals(25.0, ok(good.copy(rate = "25")).item.annualInterestRate, 0.0)
        assertEquals("deposit", errs(good.copy(deposit = "-1")).keys.single()); assertEquals("deposit", errs(good.copy(deposit = "300001")).keys.single())
        assertEquals("overpay", errs(good.copy(overpay = "-5")).keys.single()); assertEquals(0.0, ok(good.copy(overpay = "")).item.monthlyOverpayment, 0.0)
        assertEquals("date", errs(good.copy(date = "2027-02")).keys.single()); assertEquals("postcode", errs(good.copy(postcode = "NOPE")).keys.single())
    }
    @Test fun moneyAcceptsPoundSignsAndCommas() {
        assertEquals(350000.0, PropertyRules.parseMoney("£350,000")!!, 0.0); assertNull(PropertyRules.parseMoney("")); assertNull(PropertyRules.parseMoney("NaN"))
        assertEquals(350000.0, ok(good.copy(price = "350,000")).item.purchasePrice, 0.0)
    }
    @Test fun editKeepsTheIdAndStoredKey() {
        val p = AppJson.decodeFromString(PropertyList.serializer(), fixture("property_list.json")).properties[1]
        val f = PropertyRules.editForm(p)
        assertTrue(f.isEdit); assertEquals("home_2", f.id); assertEquals("450000", f.price); assertEquals("5.1", f.rate); assertTrue(f.interestOnly)
        val item = ok(f).item
        assertEquals("home_2", item.id); assertEquals(p.purchasePrice, item.purchasePrice, 0.0); assertEquals(p.mortgageTermYears, item.mortgageTermYears); assertTrue(item.isInterestOnly)
    }

    // ---- lookup and auto-fill ----
    @Test fun pickingAnAddressMatchesTheUprnByPositionAndStagesTheSoldRecord() {
        val pick = PropertyRules.pickAddress(lookup, "12 Example Road Didcot")
        assertEquals("100120012345", pick.uprn); assertEquals(300000.0, pick.sold!!.lastSoldPrice!!, 0.0)
        val unsold = PropertyRules.pickAddress(lookup, "10 Example Road Didcot")
        assertEquals("100120012340", unsold.uprn); assertNull(unsold.sold)
        assertNull(PropertyRules.pickAddress(lookup, "Not in list").uprn)
    }
    // ---- address filter ----
    private val streets = listOf("10 Example Road Didcot", "12 Example Road Didcot", "Flat 2 14 Example Road Didcot", "3 High Street Didcot", "5 HIGH STREET Didcot", "7 High Street Didcot", "9 High Street Didcot", "11 High Street Didcot", "13 High Street Didcot")
    @Test fun emptyOrBlankQueryMatchesEverythingButShowsOnlyTheFirstSix() {
        val r = PropertyRules.filterAddresses(streets, "   ")
        assertEquals(9, r.totalMatches); assertEquals(6, r.visible.size); assertTrue(r.hasMore); assertEquals((0..5).toList(), r.visible.map { it.index })
        assertEquals("Showing 6 of 9: type a house number or street to narrow", PropertyRules.filterHint(r))
    }
    @Test fun matchingIsCaseInsensitiveTrimmedAndTokensCanBeInAnyOrder() {
        assertEquals(listOf(3, 4, 5, 6, 7, 8), PropertyRules.filterAddresses(streets, "  high STREET ").visible.map { it.index })
        assertEquals(listOf(1), PropertyRules.filterAddresses(streets, "road 12").visible.map { it.index })
        assertEquals(listOf(2), PropertyRules.filterAddresses(streets, "flat 14").visible.map { it.index })
    }
    @Test fun everyTokenMustMatch() = assertEquals(0, PropertyRules.filterAddresses(streets, "12 high").totalMatches)
    @Test fun noMatchGivesAnEmptyListAndNoHint() {
        val r = PropertyRules.filterAddresses(streets, "zzz"); assertTrue(r.visible.isEmpty()); assertEquals(0, r.totalMatches); assertNull(PropertyRules.filterHint(r)); assertEquals("No address matches", PropertyRules.NO_ADDRESS_MATCH)
    }
    @Test fun fewMatchesShowNoHintAndNeverMoreThanTheCap() {
        val r = PropertyRules.filterAddresses(streets, "example"); assertEquals(3, r.totalMatches); assertFalse(r.hasMore); assertNull(PropertyRules.filterHint(r))
        assertEquals(6, PropertyRules.filterAddresses(List(40) { "$it Long Lane" }, "lane").visible.size)
        assertEquals(40, PropertyRules.filterAddresses(List(40) { "$it Long Lane" }, "lane").totalMatches)
    }
    @Test fun theOriginalIndexIsKeptSoTheUprnStillMatchesByPositionAfterFiltering() {
        val look = PropertyLookup(success = true, addresses = streets, uprns = streets.indices.map { "UPRN$it" })
        val m = PropertyRules.filterAddresses(streets, "7 high").visible.single()
        assertEquals(5, m.index); assertEquals("7 High Street Didcot", m.text)
        val pick = PropertyRules.pickAt(look, m.index)!!
        assertEquals("7 High Street Didcot", pick.address); assertEquals("UPRN5", pick.uprn)
        assertNull(PropertyRules.pickAt(look, 99)); assertNull(PropertyRules.pickAt(look.copy(uprns = emptyList()), 1)!!.uprn)
    }
    @Test fun pickingByPositionHandlesDuplicateAddressText() {
        val look = PropertyLookup(success = true, addresses = listOf("1 A St", "1 A St"), uprns = listOf("U0", "U1"))
        assertEquals("U1", PropertyRules.pickAt(look, 1)!!.uprn)
    }

    @Test fun autoFillUsesPriceTwentyPercentDepositMonthAndType() {
        val f = PropertyRules.autoFill(good, lookup.propertyDetails.getValue("12 Example Road Didcot"))
        assertEquals("300000", f.price); assertEquals("60000", f.deposit); assertEquals("2022-01", f.date); assertEquals("semi-detached", f.propertyType)
        val flat = PropertyRules.autoFill(good, lookup.propertyDetails.getValue("Flat 2 14 Example Road Didcot"))
        assertEquals("180000", flat.price); assertEquals("36000", flat.deposit); assertEquals("2020-05", flat.date); assertEquals("flat", flat.propertyType)
        listOf("detached" to "detached", "terraced" to "terraced", "terrace" to "terraced", "other" to "semi-detached").forEach { (raw, want) ->
            assertEquals(raw, want, PropertyRules.autoFill(good, PropertyAddressDetail(propertyType = raw)).propertyType)
        }
        assertEquals(good, PropertyRules.autoFill(good, PropertyAddressDetail()))
    }

    // ---- errors ----
    @Test fun errorWording() {
        assertEquals(PropertyRules.FORBIDDEN, PropertyRules.message(ApiError.Locked("Property Beta is not enabled for your account.")))
        assertTrue(PropertyRules.isForbidden(ApiError.Locked("Property Beta is not enabled for your account.")))
        assertFalse(PropertyRules.isForbidden(ApiError.Locked("You are locked")))
        assertEquals(PropertyRules.LOOKUP_LIMITED, PropertyRules.message(ApiError.RateLimited(5, "x")))
        assertEquals("Invalid UK postcode", PropertyRules.message(ApiError.Server(422, "whatever")))
        assertEquals("Maximum limit of 3 properties reached.", PropertyRules.message(ApiError.Server(400, "Maximum limit of 3 properties reached.")))
        assertEquals("offline", PropertyRules.message(ApiError.Network("offline")))
    }

    // ---- formatting ----
    @Test fun formats() {
        assertEquals("£350,000", PropertyFmt.gbp(350000.0)); assertEquals("£0", PropertyFmt.gbp(null)); assertEquals("£0", PropertyFmt.gbp(Double.NaN)); assertEquals("-£1,200", PropertyFmt.gbp(-1200.4))
        assertEquals("£353,850", PropertyFmt.gbp(353850.0)); assertEquals("£1,235", PropertyFmt.gbp(1234.5))
        assertEquals("+£53,850", PropertyFmt.signedGbp(53850.0)); assertEquals("-£100", PropertyFmt.signedGbp(-100.0))
        assertEquals("60.0%", PropertyFmt.pct(60.05)); assertEquals("60.1%", PropertyFmt.pct(60.06)); assertEquals("0.0%", PropertyFmt.pct(null)); assertEquals("+17.9%", PropertyFmt.signedPct(17.95)); assertEquals("-2.0%", PropertyFmt.signedPct(-2.0))
        assertEquals("Jan 2022", PropertyFmt.yearMonth("2022-01")); assertEquals("N/A", PropertyFmt.yearMonth("N/A")); assertEquals("N/A", PropertyFmt.yearMonth(null)); assertEquals("garbage", PropertyFmt.yearMonth("garbage")); assertEquals("2022-13", PropertyFmt.yearMonth("2022-13"))
        assertEquals("14 Jan 2022", PropertyFmt.date("2022-01-14")); assertEquals("14 Jan 2022", PropertyFmt.date("2022-01-14T00:00:00Z")); assertEquals("--/--/----", PropertyFmt.date(null)); assertEquals("nope", PropertyFmt.date("nope"))
        assertEquals("2y 3m", PropertyFmt.months(27)); assertEquals("5y", PropertyFmt.months(60)); assertEquals("7m", PropertyFmt.months(7))
    }
    @Test fun ltvTiersMatchTheWeb() {
        assertEquals("Prime Tier (< 60%)", propertyLtvTier(60.0)); assertEquals("Competitive Tier (60-75%)", propertyLtvTier(60.05)); assertEquals("Competitive Tier (60-75%)", propertyLtvTier(75.0)); assertEquals("Standard Tier", propertyLtvTier(75.1))
    }
    @Test fun milestonesAreAchievedAtOrBelowTheThreshold() {
        val ltv = calc.results!!.summary.currentLtv
        val got = calc.results!!.milestones.all.associate { it.threshold to propertyMilestoneAchieved(ltv, it.threshold) }
        assertEquals(mapOf(90 to true, 85 to true, 80 to true, 75 to true, 60 to false), got)
        assertTrue(propertyMilestoneAchieved(60.0, 60))
    }
    @Test fun attributionSharesSumTo100AndHandleZero() {
        val r = calc.results!!
        val a = propertyAttribution(r.breakdown, r.summary.interestPaidToDate)
        assertEquals(100.0, a.growth + a.principal + a.deposit + a.interest, 0.001)
        val z = propertyAttribution(PropertyBreakdown())
        assertEquals(0.0, z.growth + z.principal + z.deposit + z.interest, 0.0)
        assertEquals(0.0, propertyAttribution(PropertyBreakdown(capitalGrowth = -50.0, initialDeposit = 100.0)).growth, 0.0)
    }

    // ---- overpayment simulation (same maths as the web page) ----
    @Test fun overpaymentSavesTimeAndInterestAndZeroSavesNothing() {
        val r = calc.results!!; val p = calc.property!!
        val s200 = PropertySim.simulate(r, p.annualInterestRate, false, 200.0)
        assertTrue(s200.monthsSaved > 0); assertTrue(s200.interestSaved > 0); assertTrue(s200.overpaidMonths < s200.standardMonths)
        assertEquals(s200.monthsSaved / 12, s200.yearsSaved); assertEquals(s200.monthsSaved % 12, s200.remainingMonthsSaved)
        val s500 = PropertySim.simulate(r, p.annualInterestRate, false, 500.0)
        assertTrue(s500.interestSaved > s200.interestSaved); assertTrue(s500.monthsSaved > s200.monthsSaved)
        val s0 = PropertySim.simulate(r, p.annualInterestRate, false, 0.0)
        assertEquals(0, s0.monthsSaved); assertEquals(0.0, s0.interestSaved, 0.0)
        // The standard schedule pays off at about the end of the term: months remaining after "now".
        assertEquals(r.summary.monthsRemaining.toDouble(), s0.standardMonths.toDouble(), 2.0)
        assertTrue(s200.standardPayoffDate.matches(Regex("\\d{4}-\\d{2}")))
        assertTrue(s200.timeline.isNotEmpty() && s200.timeline.size <= 121)
    }
    @Test fun interestOnlyOverpaymentReducesTheBalanceDirectly() {
        val r = calc.results!!
        val io = PropertySim.simulate(r, 4.5, true, 1000.0)
        assertTrue(io.overpaidMonths < PropertySim.MAX_MONTHS); assertEquals(PropertySim.MAX_MONTHS, io.standardMonths)
    }
    @Test fun timelineSamplingThinsLongSeries() {
        val steps = (1..300).map { OverpaymentSim.Step("2030-01", 0.0, 0.0, 0.0, 0.0, 0.0) }
        assertEquals(100, PropertySim.sampled(steps, 294).size)   // 300 capped to 300, every 3rd
        assertEquals(50, PropertySim.sampled(steps.take(50), 100).size)
        assertEquals(35, PropertySim.sampled(steps, 64).size)      // 70 points every 2nd
    }
    @Test fun chartSeriesPerView() {
        val sim = PropertySim.simulate(calc.results!!, 4.5, false, 200.0)
        val h = PropertyCharts.series(PropertyView.Historical, calc, sim)!!; assertEquals(calc.results!!.timeSeries.size, h.labels.size); assertEquals("2022-01", h.labels.first())
        val p = PropertyCharts.series(PropertyView.Projection, calc, sim)!!; assertEquals(60, p.labels.size); assertEquals("Nov 2026", p.labels.first())
        val o = PropertyCharts.series(PropertyView.Overpayment, calc, sim)!!; assertEquals(sim.timeline.size, o.labels.size); assertEquals(3, o.lines.size)
        assertNull(PropertyCharts.series(PropertyView.Historical, PropertyCalc(), sim))
    }

    // ---- gate for the DTOs ----
    @Test fun requestBodyOmitsNullIdAndUsesServerFieldNames() {
        val body = AppJson.encodeToString(PropertyItem.serializer(), ok(good).item)
        assertFalse(body.contains("\"id\"")); assertTrue(body.contains("\"purchase_date\":\"2022-01\"")); assertTrue(body.contains("\"mortgage_term_years\":25")); assertTrue(body.contains("\"is_interest_only\":false"))
    }
}
