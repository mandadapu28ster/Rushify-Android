# Instrumented UI test coverage

All tests here run on an emulator against an in-process MockWebServer (`DeviceEnv`). No live Rushify server and no external UK API is contacted.
Run: `./gradlew :app:connectedDebugAndroidTest --offline` (or `scripts/emu.sh test-device`).

Honesty note: Property and app navigation are mapped control by control. Older screens are mapped per test class (by screen and behaviour); I did not re-audit every
single control of those older classes, so rows marked "by class" mean "covered by the named class's tests", not "every control verified".

## Property (Beta): `PropertyUiTest` (57 tests)

| Screen / control | Test(s) |
|---|---|
| More row shown only when flag true, green Beta badge (`menu_Property`, `beta_badge`) | propertyRowAndGreenBetaBadgeAreShownWhenTheServerFlagIsTrue |
| Row hidden when flag false; admin role alone does not show it | propertyRowIsHiddenWhenTheServerFlagIsFalse, adminLabelAloneDoesNotShowPropertyUnlessTheServerSaysSo |
| Row opens Property; gate follows session live | tappingThePropertyRowOpensTheProperty, gateFollowsTheSessionWhileTheScreenIsOpen |
| Loading state | loadingStateShowsAMessageThenTheContent |
| 403 not-enabled state (no data, no calls) | forbidden403ShowsTheNotEnabledMessageAndNoData |
| 500 error + Try again | serverErrorShowsTryAgainAndRetryLoads |
| Empty state + Add Your Home | emptyStateExplainsAndOffersAddYourHome |
| Header, Beta badge, location subtitle | headerShowsTitleBetaBadgeAndTheActiveHomeLocation |
| Four stat cards, UPRN banner, HPI month, UPRN not set | overviewShowsTheFourStatCardsWithTheServersNumbers, addressBannerShowsUprnAndHpiMonth, uprnNotSetIsExplained |
| Sold record banner / absent; Sales history button, dialog, Close | landRegistrySoldRecordShows..., noSoldRecordMeansNoBanner..., salesHistoryButtonOpensTheDialog... |
| Milestones achieved / not yet / next target | milestonesListEveryThreshold... |
| Attribution (four parts) | attributionShowsAllFourPartsWithShares |
| Hide-balances masking, chart hidden | hideBalancesMasksAmountsAndHidesTheChart |
| View segments Historical / Projection / Overpayment | viewSelectorSwitchesBetween... |
| Chart tap moves readout | tappingTheChartMovesTheReadout |
| Overpayment presets 50/100/200/500, free input, zero, seeded from home | overpaymentPresetsAndTheAmountFieldDriveTheResults, contractOverpaymentLoadedFromTheHomeSeedsTheCalculator |
| Home switcher chips (sets active + recalculates), Add Home (n/3) | homeChipsAreListed..., addHomeChipShowsTheCountAndOpensTheForm |
| Portfolio toggle, totals, per-home rows, tap to switch | portfolioViewToggle..., tappingAHomeInThePortfolioSwitchesToIt |
| 3-property cap (note, no form) | atThreeHomesAddIsRefusedWithTheCapMessageAndNoForm |
| Sync to Dashboard success / failure / notifies dashboard | syncToDashboardPosts..., syncToDashboardFailureIsShown |
| Sync Live Data; refresh failure keeps data | syncLiveDataRecalculatesTheActiveHome, refreshFailureKeepsTheLastData... |
| Remove: dialog cancel / confirm, last home to empty state | removeAsksFirstCancel..., removingTheLastHomeLeavesTheEmptyState |
| Settings form prefill, save body (id + fields), Cancel, back chevron, Remove in form | settingsOpensTheForm..., savingAnEditSends..., cancelAndTheBackChevron..., removeFromInsideTheForm... |
| Add form defaults, validation (postcode, all limits), lookup (bad, ok, 429, 422, empty), address chooser (filter `pf_filter`, first 6 matches `pf_addr_<i>`, "Showing 6 of N" hint, "No address matches"), selected-home card (`pf_selected`, `pf_change_address`), UPRN-only list, auto-fill block (`pf_staged`), type chips, interest-only switch, save (no id, switches to new home), server refusal keeps input | addFormStartsWith..., emptyPostcode..., everyServerLimit..., lookup* tests, lookupShowsAFilterAndTheAddresses..., changeAddressReopensTheList..., filterNarrowsTheList..., filterWithNoMatch..., moreThanSixAddresses..., uprnOnlyLookup..., typingInTheAddressFieldAfterPicking..., soldRecordOffersAutoFill..., addressWithoutASoldRecord..., propertyTypeChips..., addingAHomePosts..., serverRefusalOnSave..., interestOnlySwitch... |

## App shell and navigation: `AppNavigationUiTest` (28 tests, real MainActivity/AppRoot)

Server version footer (`server_version_footer`: "Server v0.4.3" from /api/health, and "Server version unavailable" when health fails); Connect screen, plain-http confirm and its Cancel, sign-in button enablement, sign in, sign out, Change server; bottom tabs Home/Pulse/More; every More entry
(Holdings, Sync, AI, Performance, Corporate, Connections, Add holding, Change password, Property) opens and its back returns; system back; leaving a sub screen via tab;
Property gate through /auth/me (shown, hidden, refreshed from server both ways, 403 inside the screen); Home eye toggle and More hide switch; More toggles persist.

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
| Components, More design, lock screen, detail sheet | Phase8DesignUiTest |
| Corporate actions, AI assistant | NewScreensUiTest |
| Room cache | CacheDbTest |

## NOT covered / not verified

- No new dedicated gap-filling file was written: I did not audit and add tests for every control of the older screens (e.g. Lightyear card states, every Pulse watchlist control, every add_kind_* chip) beyond what the classes above already contain.
- Refresh tokens: not exercised against the real backend (mock server only); WorkManager actually firing the weekly job on a device is not verified (only the scheduling decision and the worker body are tested); Keystore-backed storage is the existing EncryptedSharedPreferences, not asserted on a real keystore by a test.
- Biometric prompt, system notification permission sheet (granted via UiAutomation in navigation tests) and real OS back-gesture animation are not exercised.
- Real server responses and external UK APIs (Land Registry, HPI, Chimnie) are not hit by the instrumented tests; that flow was checked manually on the emulator against the local server only.
- Chart x-axis label crowding in the Historical view is cosmetic and untested.
