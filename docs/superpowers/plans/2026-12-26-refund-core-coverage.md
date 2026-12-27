# Refund core: which test covers what must survive

Points: "What must survive" in `2026-12-27-refund-core-handoff.md`. Class names without `IntegrationTest`.
**New** = written on 2026-12-27 against the unchanged code of 159ec10, green there.

## Every refund
| Point | Test |
|---|---|
| Claim committed under the lock before Mollie is called | WholeOrderCancelClaim `whileTheRefundIsAtMollie_...`, `itemClaimStoredAtTheSameMoment_...`; AdminItemCancellationConcurrency `overlappingCalls_...`; ReturnRefundRelease `doubleReleaseIs409...` |
| `lockFresh` clears the session | **New** RefundGuard `lockFresh_readsTheOrderAgain` |
| Mollie cannot be asked: nothing sent, rate limit keeps its type | RefundGuard `mollieDoesNotAnswer_noReturnRefundIsSent`, `..._noItemIsCancelled` |
| SDK never repeats the refund call | MolliePaymentServiceHttpTest `refund_5xx_isNotRetried_andStaysAmbiguous` |
| 4xx and 429 release, everything else keeps the claim | AdminItemCancellationFailure `definitiveRejection_...`, `rateLimited_...`, `ambiguousFailure_...`; ReturnRefundRelease `rejectedByProvider...`, `rateLimited...`, `ambiguousKeepsTheClaim`; WholeOrderCancelClaim `rejectedRefund_...`, `lostAnswer_...`, **new** `rateLimit_is400_andFreesTheOrder` |
| Blank refund id = unknown | AdminCancelRefund `blankRefundId_...`; LatePaymentAutoRefund `answerWithoutRefundId_...` |
| Finalize fails after the refund: claim stays, log names the id | AdminItemCancellationFailure `finalizeFailingAfterARefund_...` |
| Own refund in flight is no external one | RefundGuard `ownRefundInFlight_isNoAlert_return`, `..._itemCancel`; WholeOrderCancelClaim `ownRefundInFlight_isNoAlert`; LatePaymentAutoRefund `chargebackWhileTheRefundIsInFlight_...` |
| A second refund for a finished claim is an alert | RefundGuard `secondRefundOfAFinishedClaim_...`, `secondRefundOfAFinishedItemClaim_...` |
| Reconcile after 5 minutes, RECORD and RELEASE checks | AdminItemCancellationFailure `reconcile*`; ReturnRefundReconcile (all); WholeOrderCancelClaim `lostAnswer_...`, `wrongRelease_...`; RefundGuard `wrongReleaseOf...` |
| RECORD refuses an id already in the ledger | AdminItemCancellationFailure `reconcileRecord_rejectsARefundIdAlreadyUsed...`; ReturnRefundReconcile `recordAnAlreadyRecordedRefundIs409`; **new** WholeOrderCancelClaim `record_refusesARefundThatIsAlreadyInTheLedger` |

## Refund limit
| Point | Test |
|---|---|
| Order of the four reasons | **New** RefundGuard `severalReasonsAtOnce_areNamedInAFixedOrder` |
| Closed chargebacks count, closed external refunds do not | RefundGuard `fullChargeback_alertClosed_...`, `unclearMoney_blocksUntilTheAlertIsClosed` |
| Stuck claims count | ReturnRefundRelease `safetyNetCountsOpenClaims` |
| Text about the postage | ReturnPostageRefund `capExceeded409SendsNothing` |
| `Payment.REFUNDED` counts other states | ReturnRefundStatus `failedRefundOfAWholeOrderReturn...` |

## Whole-order cancel
| Point | Test |
|---|---|
| All refusals | AdminCancelRefund `alreadyRefundedPayment_...`, `amountMismatch_...`, `shippedOrder_...`, `shippedThenEscalated_...`, `paidOrderWithoutCapturedPayment_...`, `unsettledItemCancellationClaim_...`; AdminItemCancellation `wholeOrderCancelAfterOneItem_...` |
| Unpaid: no claim, no refund; money meanwhile: nothing changed | AdminCancelRefund `unpaidCancel_...`, `paymentArrivesBetweenPhases_...` |
| Same key, a retry cannot pay twice | MockRefundIdempotencyTest; WholeOrderCancelClaim `retryAnsweredWithAFailedRefund_...` |
| Never blocks shipping; race records the refund, 409 after the commit | WholeOrderCancelClaim `stuckClaim_...`, `shippedBeforeTheRefundIsRecorded_...`; AdminCancelRefund `brandShipsDuringRefund_...`, `itemClaimOpensDuringRefund_...`; AdminItemCancellation `itemIsCancelledWhile...` |
| Finalize: stock, ledger, payment, discount, mail | AdminCancelRefund `paidCancel_refundsReversesAndRecords`, `concurrentCancels_refundOnceAndOneWins` |

## Item cancel and return refund
| Point | Test |
|---|---|
| Item cancel rules, shipping once, CANCELLED / REFUNDED | AdminItemCancellation (all); WithdrawalRefund (all); ReturnsWithCancelledItems |
| Amount stored and re-computed, resend, abandon to FAILED | ReturnRefundRelease `ledgerReverses...`, `failedRefundCanBeResent...`; ReturnRefundReconcile `*OnResend*`; ReturnPostageRefund `resendReusesPostage` |
| PENDING until Mollie answers, one poll at once | ReturnRefundStatus (all) |
| Waiting withdrawn items get their return | WithdrawalBrandAnswer `runningReturn...` |

## Late or sold-out payment
| Point | Test |
|---|---|
| Recorded, cancelled, no ledger row, no stock change, one mail | LatePaymentAutoRefund `paymentAfterExpiry_...`, `duplicateLateWebhook_...` |
| Lost answer | LatePaymentAutoRefund `lostAnswer_*` |
| Claim left by a restart | Task 1: `serverDiesBeforeTheRefundCall_...`, `refundNeverRecorded_...` |

## Shipping, withdrawal, mails
| Point | Test |
|---|---|
| Answer first; not shipped = neither shippable nor returnable, still owed | WithdrawalBrandAnswer; WithdrawalRefund |
| Status only forward, escalation untouched | BrandShipmentIsolation `adminEscalation_...`; **new** ShippingWithCancelledItems `escalatedOrder_keepsItsStatus_...` |
| Brand sees only paid orders, foreign = unknown | BrandUnpaidOrder; BrandOrderIsolation |
| Mail failure never breaks the step | OrderEmailResilienceTest; Task 7 unit test for the log line |
