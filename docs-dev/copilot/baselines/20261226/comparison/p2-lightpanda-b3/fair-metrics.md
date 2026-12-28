# Fair comparison metrics

Stage: `fair` | warmup: 1 (discarded) | measured rounds: 5 | order: alternating | skipped cases excluded
Extra Maven args (diagnostic tier): `-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Cases | Chrome median sum (s) | lightpanda median sum (s) | lightpanda / Chrome | lightpanda faster (<0.90) | Chrome faster (>1.10) | tie (0.90-1.10) |
|---|---|---|---|---|---|---|
| 63 | 296.85 | 302.74 | 1.02 | 12 | 1 | 50 |

| Test | Chrome median | Chrome P90 | lightpanda median | lightpanda P90 | lightpanda / Chrome |
|---|---|---|---|---|---|
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testToolsEndpointCoversAllCliCommands` | 0.036 | 0.04 | 0.018 | 0.021 | 0.5 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testSessionLifecycle` | 0.077 | 0.081 | 0.04 | 0.049 | 0.519 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testOpenUsesTemporaryProfileMode` | 0.052 | 0.057 | 0.028 | 0.038 | 0.538 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#whenSayHelloThenReturnsHello` | 0.062 | 0.07 | 0.036 | 0.05 | 0.581 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#whenSayHelloThenReturnsHello` | 0.024 | 0.03 | 0.015 | 0.018 | 0.625 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testErrorHandling` | 2.164 | 2.372 | 1.79 | 2.09 | 0.827 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7a_extractSearchResults` | 5.953 | 5.976 | 4.99 | 5.975 | 0.838 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseDialogAndTabCommands` | 5.934 | 6.732 | 5.076 | 5.173 | 0.855 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFormControlsAndExports` | 4.496 | 4.649 | 3.878 | 4.861 | 0.863 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testInteractionCommands` | 9.532 | 9.684 | 8.361 | 9.295 | 0.877 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchErrorHandling` | 4.924 | 4.993 | 4.38 | 5.158 | 0.89 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchInteractiveFlow` | 7.21 | 7.458 | 6.43 | 6.646 | 0.892 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10b_discoverInputTypes` | 5.714 | 5.832 | 5.144 | 5.261 | 0.9 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4b_queryMultipleUrls` | 9.978 | 10.036 | 9.034 | 10.042 | 0.905 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5b_getSingleField` | 4.862 | 5.017 | 4.415 | 5.288 | 0.908 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1d_queryReflectsLiveDomMutations` | 5.922 | 6.07 | 5.376 | 6.171 | 0.908 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1f_secondCaptureOverwritesTheStoredCopy` | 5.866 | 5.918 | 5.411 | 6.227 | 0.922 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test4a_singleProductQuery` | 5.544 | 5.856 | 5.116 | 5.317 | 0.923 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchFormSubmission` | 5.953 | 6.242 | 5.506 | 6.414 | 0.925 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3d_findOutboundLinks` | 4.311 | 4.659 | 4.004 | 4.764 | 0.929 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#domainScopedDeepPathCookieIsScopedByPath` | 5.46 | 5.661 | 5.081 | 5.935 | 0.931 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9b_exportForDiff` | 4.214 | 4.271 | 3.944 | 4.097 | 0.936 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#rootPathCookieVisibleEverywhere` | 5.505 | 5.623 | 5.175 | 6.212 | 0.94 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3c_extractMetaTags` | 4.26 | 4.47 | 4.007 | 4.043 | 0.941 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test7b_extractIndividualPaper` | 4.154 | 4.448 | 3.913 | 4.72 | 0.942 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2a_queryNewsPageWithXSql` | 5.565 | 5.903 | 5.241 | 6.07 | 0.942 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9a_captureAndVerifyMetadata` | 4.153 | 4.369 | 3.915 | 3.985 | 0.943 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testNavigationAndStorage` | 6.422 | 6.666 | 6.086 | 7.004 | 0.948 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1k_anInvalidExpiresValueIsRejectedByName` | 4.184 | 4.341 | 3.974 | 4.054 | 0.95 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1i_expiresReadsTheStoredSnapshotInsteadOfTheLivePage` | 4.442 | 4.597 | 4.218 | 4.307 | 0.95 |
| `ai.platon.pulsar.rest.api.controller.StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` | 6.824 | 7.111 | 6.483 | 7.514 | 0.95 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1h_aReadOfAnotherUrlDoesNotTouchTheActiveTab` | 9.301 | 9.795 | 8.845 | 9.162 | 0.951 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5a_extractJobInfo` | 5.491 | 5.871 | 5.223 | 5.959 | 0.951 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1b_queryProductDetailWithXSql` | 5.538 | 6.038 | 5.271 | 5.543 | 0.952 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3a_checkHeadingsExist` | 4.039 | 4.251 | 3.873 | 4.868 | 0.959 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testCommandBatchStatefulFocusAndMouseFlow` | 4.369 | 4.53 | 4.213 | 5.007 | 0.964 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1j_expiresZeroIsTheLivePageRead` | 4.263 | 4.312 | 4.113 | 4.161 | 0.965 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6d_verifyPrivacyLink` | 4.053 | 4.292 | 3.931 | 4.751 | 0.97 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6e_exportForAuditTrail` | 4.125 | 4.247 | 4.017 | 4.055 | 0.974 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8b_quickDiffCheck` | 4.082 | 4.284 | 3.979 | 4.63 | 0.975 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test9c_captureAndExportCarryViBoundingBoxes` | 4.125 | 4.504 | 4.033 | 4.785 | 0.978 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test8a_extractAllListings` | 5.304 | 5.985 | 5.191 | 5.351 | 0.979 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1g_aReadFollowsTheActiveTabToAnotherPage` | 5.612 | 5.64 | 5.492 | 5.633 | 0.979 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10c_getFullFormHtml` | 6.122 | 6.481 | 6.003 | 6.746 | 0.981 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6b_verifyCookieBannerExists` | 4.001 | 4.157 | 3.927 | 4.67 | 0.982 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1a_extractSingleProductDetails` | 4.208 | 4.38 | 4.133 | 4.241 | 0.982 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelOnSelectorGlidesPointer` | 4.602 | 4.719 | 4.52 | 4.717 | 0.982 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test5c_exportJobsPage` | 4.078 | 4.313 | 4.012 | 4.028 | 0.984 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test3b_findImagesMissingAlt` | 4.134 | 4.303 | 4.076 | 4.128 | 0.986 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6a_verifyLegalDisclaimerExists` | 3.993 | 4.224 | 3.956 | 4.107 | 0.991 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1c_exportForOfflineAnalysis` | 7.516 | 8.249 | 7.62 | 8.354 | 1.014 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test6c_verifyAccessibilityLink` | 4.28 | 4.437 | 4.349 | 4.51 | 1.016 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2c_exportNewsPage` | 3.959 | 4.258 | 4.024 | 4.112 | 1.016 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMultipleBackAndForwardNavigation` | 8.505 | 8.808 | 8.688 | 8.776 | 1.022 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#testPageVisitWithXSqlReturnsRows` | 9.527 | 9.978 | 9.749 | 10.005 | 1.023 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test10a_discoverFormFields` | 4.062 | 4.351 | 4.181 | 4.253 | 1.029 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testMouseWheelCommand` | 4.367 | 4.595 | 4.548 | 4.654 | 1.041 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test1e_captureSurvivesTabNewAndTabSelectBack` | 5.145 | 5.239 | 5.456 | 5.643 | 1.06 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#whenSayHelloThenReturnsHello` | 0.031 | 0.042 | 0.033 | 0.036 | 1.065 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testStorageStateTools` | 4.29 | 4.566 | 4.629 | 4.715 | 1.079 |
| `ai.platon.pulsar.rest.api.controller.CommandXSqlTest#whenSayHelloThenReturnsHello` | 0.861 | 0.89 | 0.931 | 0.958 | 1.081 |
| `ai.platon.pulsar.rest.api.controller.HtmlSnapshotScenariosE2ETest#test2b_getSingleHeadline` | 4.125 | 4.369 | 4.512 | 4.541 | 1.094 |
| `ai.platon.pulsar.rest.api.controller.MCPToolControllerE2ETest#testFrameSwitchTools` | 4.942 | 5.215 | 24.124 | 25.11 | 4.881 |

## Engine RSS during measured runs

| Channel | Scope | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|
| chrome | total (5 measured runs) | 2688.1 | 1900.6 | 37 |
| chrome | renderer (--type=renderer) | 1253.6 | 815.8 | 21 |
| chrome | browser/UI (no --type=) | 546.4 | - | 5 |
| lightpanda | total (5 measured runs) | 131.9 | 95.1 | 4 |
| lightpanda | renderer (--type=renderer) |  |  | 0 |
| lightpanda | browser/UI (no --type=) | 131.9 | - | 4 |

lightpanda renders every tab inside its single per-context process, so its renderer row is 0 by design and its browser/UI row is the whole engine; compare the chrome renderer row with the lightpanda total row for page-rendering memory.

RSS covers only engine processes owned by this run, sampled every 2 s; unrelated browsers are excluded and warmup runs are not sampled. Ownership (union): descendants of this script; or a command line under `.browser4` / the run output directory; or an explicit `--user-data-dir` created after the round started. Rounds with fewer than 20 samples mark the channel `incomplete` (attribution: chrome=ok, lightpanda=ok).
