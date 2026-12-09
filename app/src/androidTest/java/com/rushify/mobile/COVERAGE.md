# Instrumented UI test coverage

All tests here run on an emulator against an in-process MockWebServer (`DeviceEnv`). No live Rushify server and no external UK API is contacted.
Run: `./gradlew :app:connectedDebugAndroidTest --offline` (or `scripts/emu.sh test-device`).

## Fast path

- All of it, in parallel on N emulators: `scripts/test-ui-sharded.sh -n 3` (builds, starts missing emulators as throw-away clones of `Pixel_API35`, installs the APKs once per emulator,
  runs `am instrument -e numShards N -e shardIndex i`, merges one pass/fail summary, exits non-zero on any failure, shuts down only the emulators it started). `--no-build` reuses the APKs, `--keep` leaves its emulators up.
- One class: `scripts/test-ui-sharded.sh -n 1 -c PropertyUiTest`, or `./gradlew :app:connectedDebugAndroidTest --offline -Pandroid.testInstrumentationRunnerArguments.class=com.rushify.mobile.PropertyUiTest`
  (add `#methodName` for a single test).
- Set window, transition and animator scale to 0 on a hand-started emulator (`adb shell settings put global window_animation_scale 0`, likewise `transition_animation_scale`, `animator_duration_scale`); the sharded script does it itself.
- `DeviceEnv.close()` waits for requests to go quiet before closing the in-memory DB (so view models cannot crash the instrumentation); the wait is adaptive (about 0.3 s, 3 s cap).
- Several tests in `PropertyUiTest` and `Phase8DesignUiTest` are merged "sectioned" tests: independent checks on one screen state, each wrapped in `section("<control or panel>") { ... }` so a failure message names the control.
  Every assertion of the former separate tests is kept; the Property table below lists the merged names.

Honesty note: Property and app navigation are mapped control by control. Older screens are mapped per test class (by screen and behaviour); I did not re-audit every
single control of those older classes, so rows marked "by class" mean "covered by the named class's tests", not "every control verified".

## Property (Beta): `PropertyUiTest` (41 tests; was 57 before same-state tests were merged, no assertion dropped; 8 added for the own valuation)

| Screen / control | Test(s) |
|---|---|
| More row shown only when flag true, green Beta badge (`menu_Property`, `beta_badge`) | propertyRowShowsWithGreenBetaBadgeOpensThePropertyAndFollowsTheSessionGate (sections: row and beta badge) |
| Row hidden when flag false; admin role alone does not show it | propertyRowIsHiddenWhenTheServerFlagIsFalse, adminLabelAloneDoesNotShowPropertyUnlessTheServerSaysSo |
| Row opens Property; gate follows session live | propertyRowShowsWithGreenBetaBadgeOpensThePropertyAndFollowsTheSessionGate (sections: tapping the row, gate follows the session) |
| Loading state | loadingStateShowsAMessageThenTheContent |
| 403 not-enabled state (no data, no calls) | forbidden403ShowsTheNotEnabledMessageAndNoData |
| 500 error + Try again | serverErrorShowsTryAgainAndRetryLoads |
| Empty state + Add Your Home | emptyStateExplainsAndOffersAddYourHome |
| Header, Beta badge, location subtitle | loadedOverviewShowsHeaderBannerStats... (section: header) |
| Four stat cards, UPRN banner, HPI month, UPRN not set | loadedOverviewShowsHeaderBannerStats... (sections: address banner, four stat cards), uprnNotSetIsExplained |
| Sold record banner / absent; Sales history button, dialog, Close | loadedOverviewShowsHeaderBannerStats... (sections: sold record banner, sales history), noSoldRecordMeansNoBanner... |
| Milestones achieved / not yet / next target | loadedOverviewShowsHeaderBannerStats... (section: milestones) |
| Attribution (four parts) | loadedOverviewShowsHeaderBannerStats... (section: attribution) |
| Hide-balances masking, chart hidden | hideBalancesMasksAmountsAndHidesTheChart |
| View segments Historical / Projection / Overpayment | chartTapMovesTheReadoutViewSelectorSwitchesViewsAndOverpaymentPresetsDriveTheResults (section: view selector) |
| Chart tap moves readout | same test (section: tapping the chart) |
| Overpayment presets 50/100/200/500, free input, zero, seeded from home | same test (section: overpayment presets), contractOverpaymentLoadedFromTheHomeSeedsTheCalculator |
| Home switcher chips (sets active + recalculates), Add Home (n/3) | homeChipsAreListed..., loadedOverviewShowsHeaderBannerStats... (section: Add Home chip) |
| Portfolio toggle, totals, per-home rows, tap to switch | loadedOverviewShowsHeaderBannerStats... (section: portfolio toggle), tappingAHomeInThePortfolioSwitchesToIt |
| 3-property cap (note, no form) | atThreeHomesAddIsRefusedWithTheCapMessageAndNoForm |
| Sync to Dashboard success / failure / notifies dashboard | syncToDashboardPostsShowsTheServerMessageNotifiesTheDashboardAndShowsAFailure (sections: success, failure) |
| Sync Live Data; refresh failure keeps data | syncLiveDataRecalculatesTheActiveHome, refreshFailureKeepsTheLastData... |
| Remove: dialog cancel / confirm, last home to empty state | removeAsksFirstCancel..., removingTheLastHomeLeavesTheEmptyState |
| Settings form prefill, save body (id + fields), Cancel, back chevron, Remove in form | settingsFormPrefillsCancelsBacksOutSavesTheEditAndRemovesFromInside (sections: prefill, Cancel, back chevron, save edit, Remove in form) |
| Add form defaults, validation (postcode, all limits), lookup (bad, ok, 429, 422, empty), address chooser (filter `pf_filter`, first 6 matches `pf_addr_<i>`, "Showing 6 of N" hint, "No address matches"), selected-home card (`pf_selected`, `pf_change_address`), UPRN-only list, auto-fill block (`pf_staged`), type chips, interest-only switch, save (no id, switches to new home), server refusal keeps input | addFormHasDefaultsRefusesEmptyPostcodeAndEveryLimitLocally... (defaults, empty postcode, every limit, bad lookup postcode), lookupChooserListsFiltersKeepsOriginalPosition... (list, no-match filter, token filter, change address, pick collapses, re-pick), addressWithoutASoldRecordHasNoAutoFill... (no sold record, auto-fill, typed address keeps card), lookupRateLimit429..., lookupWithNoAddresses..., moreThanSixAddresses..., uprnOnlyLookup..., propertyTypeChips..., addingAHomePosts..., serverRefusalOnSave..., interestOnlySwitch... |
| "Current valuation (£)" field (`pf_valuation`) under the mortgage fields; note (`pf_valuation_note`): area-estimate text with the server's HPI figure when editing and empty, generic text when adding or when the server's figure is the user's own; own-figure text once typed; "Use automatic estimate" (`pf_use_estimate`) only when non-empty, clears it | valuationFieldNoteFollowsWhatIsTypedAndTheResetButtonClearsIt (sections: editing with nothing typed, typing a figure, Use automatic estimate, note under the mortgage fields), addFormHasTheValuationFieldWithTheGenericNote (sections: empty and new, typing), anOwnFigureFromTheServerIsShownInTheFormAndNoEstimateIsOffered (sections: caption on the screen, form prefilled, emptied by hand) |
| Valuation save: number sent, shown on the screen with the "Your valuation" caption (`stat_valuation_source`), reopen shows it, clearing sends an explicit `null` and the estimate returns; empty field sends `null` (edit and add), never omitted | savingAFigureSendsItShowsYourValuationOnTheScreenAndReopensWithItThenClearingSendsNull (sections: before, save sends the number, reopening, clearing sends null, reopened form empty), savingWithTheFieldEmptyAlwaysSendsAnExplicitNullNeverOmitsIt |
| Valuation validation: text, zero, negative, over 1,000,000,000 give `pf_err_valuation` and send nothing; fixing it saves | invalidValuationShowsAnErrorUnderTheFieldAndSendsNothing (sections: text, zero, negative, too large, fix and save) |
| Hide balances masks the estimate in the note | hideBalancesMasksTheEstimateInTheNote |
| Test double (`FakePropertyServer`): number sets, absent keeps, null clears, zero refused (422) | theFakeServerKeepsOnAbsentSetsOnNumberAndClearsOnNull |

## App shell and navigation: `AppNavigationUiTest` (29 tests, real MainActivity/AppRoot)

Server version footer (`server_version_footer`: "Server v0.4.3" from /api/health, and "Server version unavailable" when health fails); Connect screen, plain-http confirm and its Cancel, sign-in button enablement, sign in, sign out, Change server; bottom tabs Home/Pulse/More; every More entry
(Holdings, Sync, AI, Performance, Corporate, Connections, Add holding, Change password, Property) opens and its back returns; system back; leaving a sub screen via tab;
Property gate through /auth/me (shown, hidden, refreshed from server both ways, 403 inside the screen); Home eye toggle and More hide switch; More toggles persist.
Property valuation across screens (aHomeValueEditedOnHoldingsShowsAsYourValuationOnThePropertyScreenAndSavingItThereUpdatesTheLine; sections: estimate first, Holdings edit of the linked line is accepted, Property reloads and shows the same figure with the caption, saving on Property updates the line and refreshes Home and Holdings).

## Holdings line linked to a home: `PropertyHoldingsLinkUiTest` (5 tests) + the real-app test above

`ManualFormHost` (Edit values) against `FakePropertyServer`, which also enforces the server's rule that a PATCH of a real-estate line needs `opened_date` and `opening_value_gbp` (400 otherwise).
| Control | Test(s) |
|---|---|
| `PROP_` line: "Linked to your Property page: editing this updates the home there too" (`linked_property_note`); opening date and amount pre-filled from the home (purchase month, deposit) with a note (`linked_prefill_note`); save sends `home_value` + `opened_date` + `opening_value_gbp`, accepted, `onChanged` and `onDone` fire, the Property valuation follows | aSyncedPropertyLineSaysItIsLinkedIsPrefilledAndSavesTheHomeValueWithOpeningDateAndAmount (sections: linked note, prefill, save) |
| Existing opening values are kept, no prefill note | aLineThatAlreadyHasOpeningValuesKeepsThemAndIsNotPrefilled |
| Ordinary real-estate line: no note, no Property request | anOrdinaryRealEstateLineHasNoNoteAndAsksNothingOfTheProperty |
| Property unreadable (403): form still opens, empty opening values are refused locally, nothing sent | withoutAReadablePropertyTheFormStillOpensAndAskForTheOpeningValuesBeforeSending |
| Form opens on fresh figures, not an earlier load | theFormOpensOnFreshFiguresNotOnWhatAnEarlierLoadHeld |

JVM side: `PropertyValuationLogicTest` (strict parsing, validation, payload number / explicit null / never omitted, note-text selection, linked key and defaults), `PropertyValuationViewModelTest`
(save sends the number or `null`, change callback, invalid input sends nothing, `invalidate`), `LinkedHoldingViewModelTest` (fresh details, linked home only for `PROP_` lines, PATCH body), and `ContractFixturesTest` (new keys modelled, one fixture with a value set).

## Version display: `VersionDisplayUiTest` (6 tests) + JVM `VersionTextTest` (10 tests)

The app version and the server version are separate, labelled lines.
| Control | Test(s) |
|---|---|
| Login: server URL line (`login_server_url`) then "Server v<version>" (`login_server_version`), no "·" join | loginShowsTheServerUrlThenALabelledServerVersion |
| Login: "Server version unavailable" on health failure / empty version | loginSaysUnavailableWhenHealthFails, loginSaysUnavailableWhenTheVersionIsEmpty |
| Login: untested-major warning kept | loginStillWarnsAboutAnUntestedMajor |
| More footer: `version_footer` (app, "Rushify for Android x (code)") and `server_version_footer` on separate lines; default "unavailable" | moreFooterShowsTheAppLineAndTheServerLineOnSeparateLines, moreFooterDefaultsToUnavailableWithoutCrashing |
| More footer through the real app (health fetched once per session scope; failure does not block) | AppNavigationUiTest.moreFooterShowsTheServerVersion..., moreFooterSaysUnavailableWhenHealthFails |

## Signed-in devices: `DevicesUiTest` (9 tests)

| Control | Test(s) |
|---|---|
| More row `menu_Devices` opens the screen | moreListsSignedInDevicesAndOpensIt; AppNavigationUiTest.devicesEntryOpensTheListAndBackReturnsToMore |
| List, "This device" marker (`device_current_<id>`) only on the current one, dates, Sign out / Revoke labels | listShowsEveryDeviceAndMarksOnlyThisOne |
| Loading, empty, error + Try again | loadingThenContent, emptyListExplainsItself, loadErrorOffersTryAgain |
| Revoke another device: confirm dialog, Cancel sends nothing, OK deletes and refreshes | revokeOtherDeviceCancelThenConfirm |
| Revoking this device warns, then signs out locally (no extra logout call) | revokingThisDeviceWarnsThenSignsOut |
| 404 and 500 on revoke shown | unknownDeviceAndServerErrorsAreShown |
| Back chevron | backChevronCallsOnBack |

Session renewal through the real app (`AppNavigationUiTest`): anExpiringAccessTokenIsRefreshedWhenTheAppOpensAndTheNewTokenIsKept, aFreshAccessTokenIsNotRefreshedOnOpen,
signOutRevokesTheDeviceOnTheServerAndReturnsToSignIn, and the login request carrying client=mobile/platform/device_name (connectThenSignIn...). The refresh logic itself
(threshold, 401 retry, single-flight, rotation, sign-out rules, worker decisions, legacy sessions, no token logging) is covered by JVM tests `TokenRefresherTest`, `DevicesTest`, `AuthViewModelTest`.

## Older screens (by class)

| Area | Class |
|---|---|
| Connect / login errors, lock, http warning, offline, quota/409/429 sync | UiFlowTest |
| Holdings: groups, filters, closed lines, Monzo sections | HoldingsParityUiTest |
| Symbol maps, Home alerts, admin reminders | Phase2UiTest |
| Home sections, wealth, performance Growth/Benchmarks/Dividends | Phase3UiTest, NewScreensUiTest |
| Pulse (radar, news, watchlists), Sync states, Connections, Change password | Phase4UiTest |
| Holding write forms (edit, sell, remove, sector, add manual kinds) | Phase5UiTest |
| Sync tab Monzo card | Phase6SyncTabUiTest |
| Navigation tidy-up | Phase7NavigationUiTest |
| Components, More design, lock screen, detail sheet (More privacy card, toggles, lock timeout, destinations and footer are one sectioned test, `morePrivacyCardTogglesLockTimeoutDestinationsAndFooter`) | Phase8DesignUiTest |
| Corporate actions, AI assistant | NewScreensUiTest |
| Room cache | CacheDbTest |

## NOT covered / not verified

- No new dedicated gap-filling file was written: I did not audit and add tests for every control of the older screens (e.g. Lightyear card states, every Pulse watchlist control, every add_kind_* chip) beyond what the classes above already contain.
- Refresh tokens: not exercised against the real backend (mock server only); WorkManager actually firing the weekly job on a device is not verified (only the scheduling decision and the worker body are tested); Keystore-backed storage is the existing EncryptedSharedPreferences, not asserted on a real keystore by a test.
- Biometric prompt, system notification permission sheet (granted via UiAutomation in navigation tests) and real OS back-gesture animation are not exercised.
- Real server responses and external UK APIs (Land Registry, HPI, Chimnie) are not hit by the instrumented tests; that flow was checked manually on the emulator against the local server only.
- Chart x-axis label crowding in the Historical view is cosmetic and untested.
