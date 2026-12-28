# Channel comparison report

| Field | Value |
|---|---|
| Run | p2-moli-a3 |
| Baseline | chrome |
| Candidate | moli |
| Stages | fair |
| Repeats | 5 |
| Commit | d4e08cf2b6857907bd724ff913bcb0745dd9980f |
| moli | moli 1.1.32 |
| Chrome | 159.0.8154.113 |
| Started | 12/26/2026 17:46:03 |

## Summary

| Verdict | Count |
|---|---|
| total | 63 |
| SAME-PASS | 63 |
| CANDIDATE-FAIL | 0 |
| CANDIDATE-SKIP | 0 |
| BASELINE-FAIL | 0 |
| BOTH-FAIL | 0 |
| BASELINE-SKIP | 0 |
| UNKNOWN | 0 |

## Differences

None: every aligned test case passed on both channels.

## Timing

Median seconds per test case (all rounds). Ratio = candidate / baseline; below 1 means the candidate is faster.

| Stage | Test | Baseline s | Candidate s | Ratio |
|---|---|---|---|---|
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 17.805 | 16.557 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 5.97 | 4.979 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 4.38 | 3.751 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 6.022 | 4.916 | 0.82 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 4.342 | 3.703 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 4.243 | 3.724 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 4.369 | 3.69 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 4.39 | 3.844 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.037 | 0.032 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 5.004 | 4.293 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 6.173 | 5.449 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 7.502 | 6.552 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 4.555 | 4.019 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 2.415 | 2.047 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 4.336 | 3.817 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 4.632 | 3.899 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 9.656 | 8.695 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 6.051 | 5.252 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 4.604 | 3.826 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 4.831 | 3.958 | 0.82 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 8.764 | 8 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 6.574 | 5.938 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.053 | 0.031 | 0.58 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.098 | 0.051 | 0.52 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 4.522 | 3.774 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.053 | 0.023 | 0.43 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.087 | 0.057 | 0.66 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 7.081 | 6.352 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 5.69 | 4.998 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 5.294 | 4.475 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 5.655 | 5.066 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 4.364 | 3.652 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 4.312 | 3.737 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 1.411 | 1.352 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 4.494 | 3.903 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 6.329 | 5.213 | 0.82 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 6.822 | 5.862 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 4.536 | 3.942 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 5.651 | 4.988 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 8.773 | 8.277 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.739 | 5.309 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 5.601 | 4.817 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.626 | 5.272 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.777 | 5.19 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.452 | 8.145 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 4.584 | 4.109 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 4.454 | 3.685 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 4.429 | 3.791 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 6.016 | 5.504 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 4.324 | 3.713 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 4.26 | 3.701 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 4.362 | 3.901 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 4.324 | 3.674 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 4.304 | 3.772 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 4.568 | 3.805 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 6.033 | 5.602 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 10.022 | 9.019 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.561 | 5.152 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 5.137 | 4.226 | 0.82 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 4.243 | 3.665 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 4.353 | 3.792 | 0.87 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 4.301 | 3.653 | 0.85 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.029 | 0.019 | 0.66 |

## Runs

| Channel | Stage | Round | Module | Exit | Seconds | Reports |
|---|---|---|---|---|---|---|
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 509.6 | 4 |
| moli | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 358.1 | 4 |
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 397 | 4 |
| moli | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 359 | 4 |
| chrome | fair | 2 | browser4-tests/browser4-rest-tests | 0 | 397.2 | 4 |
| moli | fair | 2 | browser4-tests/browser4-rest-tests | 0 | 351.1 | 4 |
| chrome | fair | 3 | browser4-tests/browser4-rest-tests | 0 | 396 | 4 |
| moli | fair | 3 | browser4-tests/browser4-rest-tests | 0 | 346.5 | 4 |
| chrome | fair | 4 | browser4-tests/browser4-rest-tests | 0 | 381.3 | 4 |
| moli | fair | 4 | browser4-tests/browser4-rest-tests | 0 | 350.9 | 4 |
| chrome | fair | 5 | browser4-tests/browser4-rest-tests | 0 | 394.6 | 4 |
| moli | fair | 5 | browser4-tests/browser4-rest-tests | 0 | 362.3 | 4 |

