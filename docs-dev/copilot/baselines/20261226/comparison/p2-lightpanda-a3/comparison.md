# Channel comparison report

| Field | Value |
|---|---|
| Run | p2-lightpanda-a3 |
| Baseline | chrome |
| Candidate | lightpanda |
| Stages | fair |
| Repeats | 5 |
| Commit | d4e08cf2b6857907bd724ff913bcb0745dd9980f |
| lightpanda | 1.1.0-nightly.13032+a60b8407e |
| Chrome | 159.0.8154.113 |
| Started | 12/26/2026 15:40:19 |

## Summary

| Verdict | Count |
|---|---|
| total | 63 |
| SAME-PASS | 61 |
| CANDIDATE-FAIL | 2 |
| CANDIDATE-SKIP | 0 |
| BASELINE-FAIL | 0 |
| BOTH-FAIL | 0 |
| BASELINE-SKIP | 0 |
| UNKNOWN | 0 |

## Differences

| Stage | Test | Baseline | Candidate | Baseline s | Candidate s | Ratio | Verdict | Attribution | Evidence |
|---|---|---|---|---|---|---|---|---|---|
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | PASS | FAIL | 4.503 | 24 | 5.33 | CANDIDATE-FAIL | pending | runs\chrome\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | PASS | FAIL | 5.391 | 4.304 | 0.8 | CANDIDATE-FAIL | pending | runs\chrome\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml |

## Timing

Median seconds per test case (all rounds). Ratio = candidate / baseline; below 1 means the candidate is faster.

| Stage | Test | Baseline s | Candidate s | Ratio |
|---|---|---|---|---|
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 14.509 | 15.71 | 1.08 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 4.973 | 4.994 | 1 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 3.616 | 3.543 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 5.127 | 5.454 | 1.06 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 3.664 | 3.294 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 3.632 | 4.043 | 1.11 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 3.663 | 3.962 | 1.08 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 3.603 | 3.497 | 0.97 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.034 | 0.03 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 4.38 | 4.508 | 1.03 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 5.514 | 5.535 | 1 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 6.725 | 6.339 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 3.935 | 4.24 | 1.08 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 1.72 | 1.404 | 0.82 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 3.558 | 3.775 | 1.06 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 3.844 | 3.931 | 1.02 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 8.875 | 8.406 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 5.391 | 4.304 | 0.8 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 3.848 | 3.663 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 3.977 | 3.894 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 7.854 | 7.836 | 1 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 5.91 | 6.002 | 1.02 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.053 | 0.033 | 0.62 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.081 | 0.04 | 0.49 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 3.876 | 3.734 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.04 | 0.02 | 0.5 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.061 | 0.035 | 0.57 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 6.306 | 6.522 | 1.03 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 4.963 | 5.056 | 1.02 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 4.503 | 24 | 5.33 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 4.927 | 5.237 | 1.06 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 3.66 | 3.694 | 1.01 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 3.588 | 3.56 | 0.99 |
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 0.865 | 0.92 | 1.06 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 3.605 | 3.464 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 5.215 | 5.472 | 1.05 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 5.228 | 5.413 | 1.04 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 3.753 | 3.908 | 1.04 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 4.955 | 5.417 | 1.09 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 6.503 | 6.147 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.353 | 5.09 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 4.616 | 4.531 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.399 | 5.473 | 1.01 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.06 | 4.718 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.161 | 8.553 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 3.929 | 4.322 | 1.1 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 3.638 | 3.441 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 3.759 | 3.923 | 1.04 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 5.323 | 5.464 | 1.03 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 3.658 | 3.795 | 1.04 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 3.57 | 3.322 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 3.651 | 4.066 | 1.11 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 3.59 | 3.325 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 3.656 | 3.395 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 3.802 | 3.9 | 1.03 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 5.049 | 5.467 | 1.08 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 9.028 | 9.024 | 1 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.38 | 5.518 | 1.03 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 4.258 | 4.088 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 3.639 | 4.05 | 1.11 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 3.558 | 3.95 | 1.11 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 3.576 | 3.939 | 1.1 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.029 | 0.014 | 0.48 |

## Runs

| Channel | Stage | Round | Module | Exit | Seconds | Reports |
|---|---|---|---|---|---|---|
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 295.6 | 4 |
| lightpanda | fair | 1 | browser4-tests/browser4-rest-tests | 1 | 305.4 | 4 |
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 279.1 | 4 |
| lightpanda | fair | 1 | browser4-tests/browser4-rest-tests | 1 | 301.3 | 4 |
| chrome | fair | 2 | browser4-tests/browser4-rest-tests | 0 | 283.4 | 4 |
| lightpanda | fair | 2 | browser4-tests/browser4-rest-tests | 1 | 307.4 | 4 |
| chrome | fair | 3 | browser4-tests/browser4-rest-tests | 0 | 291.7 | 4 |
| lightpanda | fair | 3 | browser4-tests/browser4-rest-tests | 1 | 313.2 | 4 |
| chrome | fair | 4 | browser4-tests/browser4-rest-tests | 0 | 294.7 | 4 |
| lightpanda | fair | 4 | browser4-tests/browser4-rest-tests | 1 | 312.3 | 4 |
| chrome | fair | 5 | browser4-tests/browser4-rest-tests | 0 | 318.5 | 4 |
| lightpanda | fair | 5 | browser4-tests/browser4-rest-tests | 1 | 318.2 | 4 |

