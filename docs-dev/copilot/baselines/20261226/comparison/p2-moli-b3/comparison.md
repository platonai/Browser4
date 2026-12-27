# Channel comparison report

| Field | Value |
|---|---|
| Run | p2-moli-b3 |
| Baseline | chrome |
| Candidate | moli |
| Stages | fair |
| Repeats | 5 |
| Commit | d4e08cf2b6857907bd724ff913bcb0745dd9980f |
| moli | moli 1.1.32 |
| Chrome | 159.0.8154.113 |
| Started | 12/26/2026 19:05:36 |

## Summary

| Verdict | Count |
|---|---|
| total | 63 |
| SAME-PASS | 62 |
| CANDIDATE-FAIL | 1 |
| CANDIDATE-SKIP | 0 |
| BASELINE-FAIL | 0 |
| BOTH-FAIL | 0 |
| BASELINE-SKIP | 0 |
| UNKNOWN | 0 |

## Differences

| Stage | Test | Baseline | Candidate | Baseline s | Candidate s | Ratio | Verdict | Attribution | Evidence |
|---|---|---|---|---|---|---|---|---|---|
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | PASS | FAIL | 6.607 | 5.998 | 0.91 | CANDIDATE-FAIL | pending | runs\chrome\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\moli\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\moli\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\moli\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\moli\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\moli\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml |

## Timing

Median seconds per test case (all rounds). Ratio = candidate / baseline; below 1 means the candidate is faster.

| Stage | Test | Baseline s | Candidate s | Ratio |
|---|---|---|---|---|
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 10.463 | 9.627 | 0.92 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 5.968 | 4.978 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 4.306 | 3.694 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 6.153 | 4.924 | 0.8 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 4.359 | 3.697 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 4.308 | 3.692 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 4.308 | 3.696 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 4.306 | 3.78 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.034 | 0.036 | 1.06 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 4.983 | 4.281 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 6.176 | 5.364 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 7.389 | 6.506 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 4.565 | 4.015 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 2.307 | 2.034 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 4.354 | 3.862 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 4.607 | 3.931 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 9.58 | 8.537 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 6.071 | 5.225 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 4.6 | 3.856 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 4.623 | 3.895 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 8.716 | 7.964 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 6.607 | 5.998 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.059 | 0.032 | 0.54 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.107 | 0.048 | 0.45 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 4.479 | 3.845 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.055 | 0.024 | 0.44 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.083 | 0.05 | 0.6 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 6.989 | 6.415 | 0.92 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 5.591 | 5.05 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 5.266 | 4.461 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 5.615 | 4.99 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 4.257 | 3.675 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 4.299 | 3.681 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 1.368 | 1.336 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 4.407 | 3.884 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 5.543 | 5.298 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 6.529 | 5.864 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 4.515 | 3.941 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 5.942 | 4.988 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 8.753 | 8.16 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.764 | 5.362 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 5.432 | 4.915 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.703 | 5.316 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.772 | 5.149 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.514 | 8.214 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 4.598 | 4.083 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 4.374 | 3.656 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 4.457 | 3.741 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 6.075 | 5.478 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 4.317 | 3.704 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 4.261 | 3.66 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 4.331 | 3.894 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 4.272 | 3.69 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 4.274 | 3.734 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 4.492 | 3.708 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 6.061 | 4.898 | 0.81 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 10.025 | 9.008 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.72 | 5.22 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 5.13 | 4.198 | 0.82 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 4.286 | 3.658 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 4.314 | 3.942 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 4.246 | 3.592 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.03 | 0.019 | 0.63 |

## Runs

| Channel | Stage | Round | Module | Exit | Seconds | Reports |
|---|---|---|---|---|---|---|
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 447.5 | 4 |
| moli | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 360.2 | 4 |
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 386.6 | 4 |
| moli | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 348.6 | 4 |
| chrome | fair | 2 | browser4-tests/browser4-rest-tests | 0 | 434.7 | 4 |
| moli | fair | 2 | browser4-tests/browser4-rest-tests | 1 | 367.9 | 4 |
| chrome | fair | 3 | browser4-tests/browser4-rest-tests | 0 | 383.5 | 4 |
| moli | fair | 3 | browser4-tests/browser4-rest-tests | 0 | 349.7 | 4 |
| chrome | fair | 4 | browser4-tests/browser4-rest-tests | 0 | 385.7 | 4 |
| moli | fair | 4 | browser4-tests/browser4-rest-tests | 0 | 337.1 | 4 |
| chrome | fair | 5 | browser4-tests/browser4-rest-tests | 0 | 377.5 | 4 |
| moli | fair | 5 | browser4-tests/browser4-rest-tests | 0 | 338.9 | 4 |

