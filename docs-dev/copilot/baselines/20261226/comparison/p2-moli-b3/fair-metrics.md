# Fair comparison metrics

Stage: `fair` | warmup: 1 (discarded) | measured rounds: 5 | order: alternating | skipped cases excluded
Extra Maven args (diagnostic tier): `-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Cases | Chrome median sum (s) | moli median sum (s) | moli / Chrome | moli faster (<0.90) | Chrome faster (>1.10) | tie (0.90-1.10) |
|---|---|---|---|---|---|---|
| 63 | 310.09 | 272.17 | 0.878 | 48 | 0 | 15 |

| Test | Chrome median | Chrome P90 | moli median | moli P90 | moli / Chrome |
|---|---|---|---|---|---|
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.055 | 0.058 | 0.024 | 0.025 | 0.436 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.107 | 0.113 | 0.048 | 0.057 | 0.449 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.059 | 0.061 | 0.032 | 0.044 | 0.542 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.083 | 0.095 | 0.05 | 0.059 | 0.602 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.03 | 0.036 | 0.019 | 0.023 | 0.633 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 6.153 | 6.282 | 4.924 | 5.028 | 0.8 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 6.061 | 6.45 | 4.898 | 5.474 | 0.808 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 5.13 | 5.198 | 4.198 | 4.348 | 0.818 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 4.492 | 4.716 | 3.708 | 3.873 | 0.825 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 5.968 | 5.977 | 4.978 | 4.982 | 0.834 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 4.374 | 4.517 | 3.656 | 3.671 | 0.836 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 4.6 | 4.741 | 3.856 | 3.949 | 0.838 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 4.457 | 4.51 | 3.741 | 3.844 | 0.839 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 5.942 | 6.244 | 4.988 | 5.667 | 0.839 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 4.623 | 4.653 | 3.895 | 4.075 | 0.843 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 4.246 | 4.435 | 3.592 | 3.698 | 0.846 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 5.266 | 5.354 | 4.461 | 4.514 | 0.847 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 4.359 | 4.46 | 3.697 | 3.775 | 0.848 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 4.286 | 4.369 | 3.658 | 3.717 | 0.853 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 4.607 | 4.723 | 3.931 | 3.984 | 0.853 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 4.299 | 4.334 | 3.681 | 3.779 | 0.856 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 4.308 | 4.363 | 3.692 | 3.744 | 0.857 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 4.308 | 4.372 | 3.696 | 3.793 | 0.858 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 4.317 | 4.429 | 3.704 | 3.808 | 0.858 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 4.306 | 4.499 | 3.694 | 3.784 | 0.858 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 4.479 | 4.511 | 3.845 | 3.954 | 0.858 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 4.261 | 4.295 | 3.66 | 3.732 | 0.859 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 4.983 | 5.088 | 4.281 | 4.385 | 0.859 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 6.071 | 6.248 | 5.225 | 5.26 | 0.861 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 4.257 | 4.423 | 3.675 | 3.734 | 0.863 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.514 | 9.939 | 8.214 | 8.503 | 0.863 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 4.272 | 4.357 | 3.69 | 3.743 | 0.864 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 6.176 | 6.268 | 5.364 | 5.419 | 0.869 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 4.515 | 4.564 | 3.941 | 4.047 | 0.873 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 4.274 | 4.337 | 3.734 | 3.792 | 0.874 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 4.306 | 4.473 | 3.78 | 3.888 | 0.878 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 4.565 | 4.594 | 4.015 | 4.133 | 0.88 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 7.389 | 7.401 | 6.506 | 6.743 | 0.88 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 4.407 | 4.486 | 3.884 | 3.968 | 0.881 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 2.307 | 2.448 | 2.034 | 2.097 | 0.882 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 4.354 | 4.395 | 3.862 | 3.923 | 0.887 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 4.598 | 4.669 | 4.083 | 4.171 | 0.888 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 5.615 | 5.749 | 4.99 | 5.218 | 0.889 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 9.58 | 9.713 | 8.537 | 8.708 | 0.891 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.772 | 5.831 | 5.149 | 5.321 | 0.892 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 6.529 | 6.987 | 5.864 | 5.998 | 0.898 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 4.331 | 4.377 | 3.894 | 3.947 | 0.899 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 10.025 | 10.032 | 9.008 | 9.031 | 0.899 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 6.075 | 6.313 | 5.478 | 5.826 | 0.902 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 5.591 | 5.651 | 5.05 | 5.088 | 0.903 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 5.432 | 5.468 | 4.915 | 4.987 | 0.905 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 6.607 | 6.749 | 5.998 | 23.628 | 0.908 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.72 | 6.486 | 5.22 | 5.254 | 0.913 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 4.314 | 4.455 | 3.942 | 4.157 | 0.914 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 8.716 | 8.812 | 7.964 | 8.075 | 0.914 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 6.989 | 7.065 | 6.415 | 6.585 | 0.918 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 10.463 | 11.048 | 9.627 | 10.718 | 0.92 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.764 | 5.891 | 5.362 | 5.417 | 0.93 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 8.753 | 8.904 | 8.16 | 8.371 | 0.932 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.703 | 5.73 | 5.316 | 5.412 | 0.932 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 5.543 | 6.35 | 5.298 | 5.364 | 0.956 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 1.368 | 1.393 | 1.336 | 1.465 | 0.977 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.034 | 0.043 | 0.036 | 0.04 | 1.059 |

## Engine RSS during measured runs

| Channel | Scope | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|
| chrome | total (5 measured runs) | 2652.5 | 1862.5 | 37 |
| chrome | renderer (--type=renderer) | 1258.6 | 801.4 | 21 |
| chrome | browser/UI (no --type=) | 539.2 | - | 4 |
| moli | total (5 measured runs) | 217.8 | 144.3 | 3 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 217.8 | - | 3 |

moli renders every tab inside its single per-context process, so its renderer row is 0 by design and its browser/UI row is the whole engine; compare the chrome renderer row with the moli total row for page-rendering memory.

RSS covers only engine processes owned by this run, sampled every 2 s; unrelated browsers are excluded and warmup runs are not sampled. Ownership (union): descendants of this script; or a command line under `.browser4` / the run output directory; or an explicit `--user-data-dir` created after the round started. Rounds with fewer than 20 samples mark the channel `incomplete` (attribution: chrome=ok, moli=ok).
