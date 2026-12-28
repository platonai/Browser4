# Channel comparison report

| Field | Value |
|---|---|
| Run | p2-lightpanda-b3 |
| Baseline | chrome |
| Candidate | lightpanda |
| Stages | fair |
| Repeats | 5 |
| Commit | d4e08cf2b6857907bd724ff913bcb0745dd9980f |
| lightpanda | 1.1.0-nightly.13032+a60b8407e |
| Chrome | 159.0.8154.113 |
| Started | 12/26/2026 16:41:40 |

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
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | PASS | FAIL | 4.942 | 24.124 | 4.88 | CANDIDATE-FAIL | pending | runs\chrome\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | PASS | FAIL | 5.934 | 5.076 | 0.86 | CANDIDATE-FAIL | pending | runs\chrome\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\chrome\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-01\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-02\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-03\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-04\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml<br>runs\lightpanda\fair\round-05\browser4-tests__browser4-rest-tests\TEST-ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest.xml |

## Timing

Median seconds per test case (all rounds). Ratio = candidate / baseline; below 1 means the candidate is faster.

| Stage | Test | Baseline s | Candidate s | Ratio |
|---|---|---|---|---|
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 9.527 | 9.749 | 1.02 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 5.953 | 4.99 | 0.84 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 4.154 | 3.913 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 5.304 | 5.191 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 4.082 | 3.979 | 0.97 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 4.153 | 3.915 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 4.214 | 3.944 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 4.125 | 4.033 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.031 | 0.033 | 1.06 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 4.924 | 4.38 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 5.953 | 5.506 | 0.92 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 7.21 | 6.43 | 0.89 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 4.369 | 4.213 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 2.164 | 1.79 | 0.83 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 4.125 | 4.017 | 0.97 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 4.496 | 3.878 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 9.532 | 8.361 | 0.88 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 5.934 | 5.076 | 0.86 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 4.367 | 4.548 | 1.04 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 4.602 | 4.52 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 8.505 | 8.688 | 1.02 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 6.422 | 6.086 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.052 | 0.028 | 0.54 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.077 | 0.04 | 0.52 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 4.29 | 4.629 | 1.08 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.036 | 0.018 | 0.5 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.062 | 0.036 | 0.58 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 6.824 | 6.483 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 5.46 | 5.081 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 4.942 | 24.124 | 4.88 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 5.505 | 5.175 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 4.053 | 3.931 | 0.97 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 4.001 | 3.927 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 0.861 | 0.931 | 1.08 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 4.062 | 4.181 | 1.03 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 5.714 | 5.144 | 0.9 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 6.122 | 6.003 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 4.208 | 4.133 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 5.538 | 5.271 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 7.516 | 7.62 | 1.01 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.922 | 5.376 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 5.145 | 5.456 | 1.06 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.866 | 5.411 | 0.92 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.612 | 5.492 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.301 | 8.845 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 4.442 | 4.218 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 4.28 | 4.349 | 1.02 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 4.263 | 4.113 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 5.565 | 5.241 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 4.125 | 4.512 | 1.09 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 3.959 | 4.024 | 1.02 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 4.039 | 3.873 | 0.96 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 4.134 | 4.076 | 0.99 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 4.26 | 4.007 | 0.94 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 4.311 | 4.004 | 0.93 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 5.544 | 5.116 | 0.92 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 9.978 | 9.034 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.491 | 5.223 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 4.862 | 4.415 | 0.91 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 4.078 | 4.012 | 0.98 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 3.993 | 3.956 | 0.99 |
| fair | `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 4.184 | 3.974 | 0.95 |
| fair | `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.024 | 0.015 | 0.62 |

## Runs

| Channel | Stage | Round | Module | Exit | Seconds | Reports |
|---|---|---|---|---|---|---|
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 307.5 | 4 |
| lightpanda | fair | 1 | browser4-tests/browser4-rest-tests | 1 | 320 | 4 |
| chrome | fair | 1 | browser4-tests/browser4-rest-tests | 0 | 299.3 | 4 |
| lightpanda | fair | 1 | browser4-tests/browser4-rest-tests | 1 | 320.3 | 4 |
| chrome | fair | 2 | browser4-tests/browser4-rest-tests | 0 | 307 | 4 |
| lightpanda | fair | 2 | browser4-tests/browser4-rest-tests | 1 | 316.3 | 4 |
| chrome | fair | 3 | browser4-tests/browser4-rest-tests | 0 | 314.8 | 4 |
| lightpanda | fair | 3 | browser4-tests/browser4-rest-tests | 1 | 318.8 | 4 |
| chrome | fair | 4 | browser4-tests/browser4-rest-tests | 0 | 320.9 | 4 |
| lightpanda | fair | 4 | browser4-tests/browser4-rest-tests | 1 | 330.9 | 4 |
| chrome | fair | 5 | browser4-tests/browser4-rest-tests | 0 | 320.9 | 4 |
| lightpanda | fair | 5 | browser4-tests/browser4-rest-tests | 1 | 337.6 | 4 |

