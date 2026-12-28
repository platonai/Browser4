# Fair comparison metrics

Stage: `fair` | warmup: 1 (discarded) | measured rounds: 5 | order: alternating | skipped cases excluded
Extra Maven args (diagnostic tier): `(none)`

| Cases | Chrome median sum (s) | lightpanda median sum (s) | lightpanda / Chrome | lightpanda faster (<0.90) | Chrome faster (>1.10) | tie (0.90-1.10) |
|---|---|---|---|---|---|---|
| 63 | 273.22 | 294.4 | 1.078 | 9 | 6 | 48 |

| Test | Chrome median | Chrome P90 | lightpanda median | lightpanda P90 | lightpanda / Chrome |
|---|---|---|---|---|---|
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.029 | 0.042 | 0.014 | 0.018 | 0.483 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.081 | 0.09 | 0.04 | 0.043 | 0.494 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.04 | 0.047 | 0.02 | 0.021 | 0.5 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.061 | 0.077 | 0.035 | 0.045 | 0.574 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.053 | 0.063 | 0.033 | 0.045 | 0.623 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 5.391 | 6.838 | 4.304 | 5.03 | 0.798 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 1.72 | 3.317 | 1.404 | 1.558 | 0.816 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.034 | 0.042 | 0.03 | 0.037 | 0.882 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 3.664 | 4.56 | 3.294 | 3.797 | 0.899 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 3.59 | 4.799 | 3.325 | 4.135 | 0.926 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 3.656 | 3.777 | 3.395 | 4.03 | 0.929 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 3.57 | 3.784 | 3.322 | 4.146 | 0.931 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.06 | 5.963 | 4.718 | 5.394 | 0.932 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.161 | 9.766 | 8.553 | 9.357 | 0.934 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 6.725 | 7.587 | 6.339 | 6.569 | 0.943 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 6.503 | 8.02 | 6.147 | 6.586 | 0.945 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 3.638 | 4.01 | 3.441 | 3.92 | 0.946 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 8.875 | 10.08 | 8.406 | 8.701 | 0.947 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.353 | 5.535 | 5.09 | 5.588 | 0.951 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 3.848 | 4.403 | 3.663 | 3.818 | 0.952 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 4.258 | 4.724 | 4.088 | 4.3 | 0.96 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 3.605 | 3.882 | 3.464 | 4.107 | 0.961 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 3.876 | 4.635 | 3.734 | 4.559 | 0.963 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 3.603 | 3.777 | 3.497 | 4.123 | 0.971 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 3.977 | 4.982 | 3.894 | 4.563 | 0.979 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 3.616 | 3.773 | 3.543 | 3.843 | 0.98 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 4.616 | 4.755 | 4.531 | 4.79 | 0.982 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 3.588 | 3.768 | 3.56 | 3.943 | 0.992 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 7.854 | 9.051 | 7.836 | 7.947 | 0.998 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 9.028 | 9.042 | 9.024 | 9.029 | 1 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 5.514 | 6.802 | 5.535 | 5.657 | 1.004 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 4.973 | 4.983 | 4.994 | 4.995 | 1.004 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 3.66 | 3.833 | 3.694 | 3.958 | 1.009 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.399 | 5.538 | 5.473 | 6.174 | 1.014 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 5.91 | 6.642 | 6.002 | 6.21 | 1.016 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 4.963 | 5.259 | 5.056 | 5.393 | 1.019 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 3.844 | 4.475 | 3.931 | 4.246 | 1.023 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 5.323 | 5.597 | 5.464 | 6.04 | 1.026 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.38 | 5.58 | 5.518 | 5.681 | 1.026 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 3.802 | 3.987 | 3.9 | 4.01 | 1.026 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 4.38 | 4.702 | 4.508 | 4.86 | 1.029 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 6.306 | 6.708 | 6.522 | 6.75 | 1.034 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 5.228 | 5.437 | 5.413 | 5.673 | 1.035 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 3.658 | 4.392 | 3.795 | 4.081 | 1.037 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 3.753 | 3.835 | 3.908 | 4.053 | 1.041 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 3.759 | 4.791 | 3.923 | 4.174 | 1.044 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 5.215 | 5.428 | 5.472 | 6 | 1.049 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 3.558 | 3.811 | 3.775 | 4.204 | 1.061 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 4.927 | 5.667 | 5.237 | 5.31 | 1.063 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 0.865 | 0.898 | 0.92 | 0.97 | 1.064 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 5.127 | 5.623 | 5.454 | 6.026 | 1.064 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 3.935 | 5.209 | 4.24 | 4.462 | 1.078 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 3.663 | 4.399 | 3.962 | 4.198 | 1.082 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 14.509 | 16.999 | 15.71 | 16.376 | 1.083 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 5.049 | 6.267 | 5.467 | 5.758 | 1.083 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 4.955 | 5.368 | 5.417 | 5.771 | 1.093 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 3.929 | 3.986 | 4.322 | 4.463 | 1.1 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 3.576 | 3.929 | 3.939 | 3.989 | 1.102 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 3.558 | 3.667 | 3.95 | 4.277 | 1.11 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 3.632 | 4.409 | 4.043 | 4.077 | 1.113 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 3.639 | 4.828 | 4.05 | 4.509 | 1.113 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 3.651 | 3.736 | 4.066 | 4.105 | 1.114 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 4.503 | 5.044 | 24 | 24.275 | 5.33 |

## Engine RSS during measured runs

| Channel | Scope | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|
| chrome | total (5 measured runs) | 2674.7 | 1932.6 | 38 |
| chrome | renderer (--type=renderer) | 1263.5 | 834.6 | 22 |
| chrome | browser/UI (no --type=) | 542.8 | - | 5 |
| lightpanda | total (5 measured runs) | 131.9 | 95.3 | 4 |
| lightpanda | renderer (--type=renderer) |  |  | 0 |
| lightpanda | browser/UI (no --type=) | 131.9 | - | 4 |

lightpanda renders every tab inside its single per-context process, so its renderer row is 0 by design and its browser/UI row is the whole engine; compare the chrome renderer row with the lightpanda total row for page-rendering memory.

RSS covers only engine processes owned by this run, sampled every 2 s; unrelated browsers are excluded and warmup runs are not sampled. Ownership (union): descendants of this script; or a command line under `.browser4` / the run output directory; or an explicit `--user-data-dir` created after the round started. Rounds with fewer than 20 samples mark the channel `incomplete` (attribution: chrome=ok, lightpanda=ok).
