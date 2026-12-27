# Fair comparison metrics

Stage: `fair` | warmup: 1 (discarded) | measured rounds: 5 | order: alternating | skipped cases excluded
Extra Maven args (diagnostic tier): `(none)`

| Cases | Chrome median sum (s) | moli median sum (s) | moli / Chrome | moli faster (<0.90) | Chrome faster (>1.10) | tie (0.90-1.10) |
|---|---|---|---|---|---|---|
| 63 | 319.38 | 280.21 | 0.877 | 51 | 0 | 12 |

| Test | Chrome median | Chrome P90 | moli median | moli P90 | moli / Chrome |
|---|---|---|---|---|---|
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.053 | 0.056 | 0.023 | 0.025 | 0.434 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.098 | 0.109 | 0.051 | 0.053 | 0.52 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.053 | 0.068 | 0.031 | 0.033 | 0.585 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.029 | 0.03 | 0.019 | 0.03 | 0.655 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.087 | 0.099 | 0.057 | 0.067 | 0.655 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 6.022 | 6.253 | 4.916 | 5.765 | 0.816 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 4.831 | 4.966 | 3.958 | 4.006 | 0.819 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 5.137 | 5.258 | 4.226 | 4.45 | 0.823 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 6.329 | 6.476 | 5.213 | 5.287 | 0.824 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 4.454 | 4.503 | 3.685 | 3.706 | 0.827 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 4.604 | 4.638 | 3.826 | 3.864 | 0.831 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 4.568 | 4.684 | 3.805 | 3.848 | 0.833 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 5.97 | 5.986 | 4.979 | 4.989 | 0.834 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 4.522 | 4.603 | 3.774 | 3.982 | 0.835 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 4.364 | 4.393 | 3.652 | 3.767 | 0.837 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 4.632 | 4.767 | 3.899 | 4.002 | 0.842 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 4.369 | 4.445 | 3.69 | 3.714 | 0.845 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 5.294 | 5.383 | 4.475 | 4.579 | 0.845 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 2.415 | 2.512 | 2.047 | 2.131 | 0.848 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 4.301 | 4.365 | 3.653 | 3.688 | 0.849 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 4.324 | 4.427 | 3.674 | 3.72 | 0.85 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 4.342 | 4.399 | 3.703 | 3.733 | 0.853 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 4.429 | 4.473 | 3.791 | 3.85 | 0.856 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 4.38 | 4.553 | 3.751 | 4.006 | 0.856 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 5.004 | 5.149 | 4.293 | 4.424 | 0.858 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 6.822 | 7.037 | 5.862 | 6.062 | 0.859 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 4.324 | 4.361 | 3.713 | 3.823 | 0.859 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 5.601 | 5.684 | 4.817 | 5.077 | 0.86 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.452 | 10.288 | 8.145 | 8.817 | 0.862 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 4.243 | 4.296 | 3.665 | 3.752 | 0.864 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.037 | 0.04 | 0.032 | 0.036 | 0.865 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 4.312 | 4.388 | 3.737 | 3.751 | 0.867 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 4.494 | 4.616 | 3.903 | 4.052 | 0.868 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 6.051 | 6.284 | 5.252 | 5.307 | 0.868 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 4.536 | 4.715 | 3.942 | 4.125 | 0.869 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 4.26 | 4.494 | 3.701 | 3.711 | 0.869 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 4.353 | 4.572 | 3.792 | 3.886 | 0.871 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 7.502 | 7.608 | 6.552 | 6.658 | 0.873 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 4.304 | 4.34 | 3.772 | 3.856 | 0.876 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 4.39 | 4.422 | 3.844 | 3.86 | 0.876 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 5.69 | 5.753 | 4.998 | 5.19 | 0.878 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 4.243 | 4.523 | 3.724 | 3.759 | 0.878 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 4.336 | 4.567 | 3.817 | 3.923 | 0.88 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 4.555 | 4.693 | 4.019 | 4.089 | 0.882 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 5.651 | 5.974 | 4.988 | 5.731 | 0.883 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 6.173 | 6.238 | 5.449 | 5.645 | 0.883 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 4.362 | 4.545 | 3.901 | 4.015 | 0.894 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 5.655 | 5.748 | 5.066 | 5.127 | 0.896 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 4.584 | 4.657 | 4.109 | 4.351 | 0.896 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 7.081 | 7.194 | 6.352 | 6.666 | 0.897 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.777 | 5.902 | 5.19 | 5.248 | 0.898 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 9.656 | 9.715 | 8.695 | 8.884 | 0.9 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 10.022 | 10.034 | 9.019 | 9.026 | 0.9 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 6.574 | 6.651 | 5.938 | 5.982 | 0.903 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 8.764 | 8.765 | 8 | 8.04 | 0.913 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 6.016 | 6.41 | 5.504 | 5.793 | 0.915 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.739 | 5.843 | 5.309 | 5.417 | 0.925 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.561 | 5.646 | 5.152 | 5.182 | 0.926 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 6.033 | 6.253 | 5.602 | 5.699 | 0.929 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 17.805 | 21.109 | 16.557 | 19.277 | 0.93 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.626 | 5.791 | 5.272 | 5.332 | 0.937 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 8.773 | 9.423 | 8.277 | 8.352 | 0.943 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 1.411 | 1.428 | 1.352 | 1.392 | 0.958 |

## Engine RSS during measured runs

| Channel | Scope | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|
| chrome | total (5 measured runs) | 2648.5 | 1854.2 | 36 |
| chrome | renderer (--type=renderer) | 1262.1 | 796.9 | 21 |
| chrome | browser/UI (no --type=) | 541.1 | - | 4 |
| moli | total (5 measured runs) | 189 | 137.3 | 3 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 189 | - | 3 |

moli renders every tab inside its single per-context process, so its renderer row is 0 by design and its browser/UI row is the whole engine; compare the chrome renderer row with the moli total row for page-rendering memory.

RSS covers only engine processes owned by this run, sampled every 2 s; unrelated browsers are excluded and warmup runs are not sampled. Ownership (union): descendants of this script; or a command line under `.browser4` / the run output directory; or an explicit `--user-data-dir` created after the round started. Rounds with fewer than 20 samples mark the channel `incomplete` (attribution: chrome=ok, moli=ok).
