# B3: Withdrawal Receipt and Mail Texts

> One fresh builder. Superpowers: test-driven-development, verification-before-completion. Ponytail level full. This file is enough; no other plan is needed.

**Goal:** whoever withdraws gets a complete receipt (name, e-mail, items, note, return address, date and time; § 356a BGB) that a short mail outage does not swallow, and no mail says something the new terms contradict.
**Size:** today's text mail stays a text mail. No outbox table, no job, no new template, no migration.
**Read from** backend 47d0e5e, website e09fe45. Nothing was run. Find methods by name, not by line. B = `backend/src/main/java/com/enunas/backend/`, T = `backend/src/test/java/com/enunas/backend/`, R = `backend/src/main/resources/`.
**Start:** after GUARD-1 is committed and reviewed. **Build B3 before B2**: B2 (plan-b2-order-mail.md) uses the sending method of Task 2 and waits for the website anyway.
**Tests:** only `W/mvnt.sh <-Dtest value>`. Copy this file to `docs/superpowers/plans/2026-12-25-withdrawal-receipt.md` in the first commit. No push, no deploy.

## Checked facts
- Spring Boot 4.1.3, Spring Framework 7.0.11. `org.springframework.core.retry.RetryTemplate` and `RetryPolicy` exist in spring-core. `@Retryable` exists in spring-context (`org.springframework.resilience.annotation`), and needs `@EnableResilientMethods`, which the project does not have.
- `@EnableAsync` is on `BackendApplication`; today only `ImageProcessingService.onUploaded` is `@Async`. Property `spring.task.execution.shutdown.await-termination` exists.
- `WithdrawalEmailListener` already runs AFTER_COMMIT, so no mail goes out for a rolled-back withdrawal. Keep that.
- The website already reads `customerName?: string | null` of the lookup (`lib/api/modules/withdrawalApi.ts`, `widerruf/page.tsx`).

## Decision: RetryTemplate instead of the annotation
Same Spring retry, but called in code. With `@Async` plus `@Retryable` on one method the last failure ends in Spring's general async handler, so the marker `EMAIL_DELIVERY_FAILURE type=... order=...`, which the owner's weekly look needs, would be lost. With `RetryTemplate` one try/catch writes it. It also needs no second proxy, so no order of proxies to get wrong.

## Global constraints
- `@Async` works only through the Spring bean: call the new method from another class, never with `this.` from inside `EmailService`.
- Only the receipt (and in B2 the order mail) is retried. All other mails stay as they are: they run on the request thread, a retry there would hold the customer's request for minutes.
- Build the text before the async call. Nothing in the background may touch the database.
- `@MockitoBean EmailService` replaces the proxied bean, so in those tests the new method is an ordinary synchronous mock call. No waiting needed.
- Never weaken a test. Allowed changes are named in each task; any other red test: stop and report.

### Task 1: The two small tests from the review
**Files:** T`order/integration/UnavailableProductCheckoutIntegrationTest.java`, T`discount/integration/DiscountApprovalIntegrationTest.java`. No main code: both must pass at once.
- [ ] `listingInAnotherCurrency_cannotBeOrdered_whenTheEuroLineComesFirst`: like `listingInAnotherCurrency_cannotBeOrdered`, cart `List.of(item(euro, 1), item(forint, 1))`: preview and order refused with `"Listing " + forint + " is no longer available"`, 0 orders.
- [ ] `block_worksWhileTheBrandIsSuspended`: `code("APPROVED", null)`, then `UPDATE brand_partners SET status = 'SUSPENDED'`, `decide(admin(), id, "block", null)`: 200, `approval_status` BLOCKED.
- [ ] Prove each by breaking the code once: check only the first line's currency; apply the suspended check to block too. See red, undo, see green, put both outputs in the report.
- [ ] Commit `test: currency of every cart line, block a code of a suspended brand`

### Task 2: A text mail that is tried again in the background
**Files:** Modify B`user/EmailService.java`, R`application.yaml`, `backend/src/test/resources/application-test.yaml`. Test: T`user/EmailServiceTest.java`; create T`user/integration/ReliableMailIntegrationTest.java` (extends `AbstractDiscountIntegrationTest`, `@MockitoBean JavaMailSender`, real `EmailService`).
**Produces:**
```java
// EmailService
@Async
public void sendPlainTextEmailReliably(String type, String reference, String to, String subject, String content)
private void retry(String type, String reference, Runnable send)      // B2 uses it for the HTML mail
static RetryPolicy retryPolicy(Duration firstDelay)                    // package-private for the test
```
- [ ] Step 1: failing tests.
  - `retriesForSomeMinutes` (unit): `retryPolicy(Duration.ofSeconds(10)).getBackOff().start()`: the first five `nextBackOff()` are 10, 30, 90, 180, 180 seconds (in ms), together about 8 minutes (owner: "some minutes").
  - `failedMail_isSentByALaterAttempt`: `send(SimpleMailMessage)` throws `MailSendException` twice, then works: 3 calls, log has no `EMAIL_DELIVERY_FAILURE`.
  - `givesUp_andLeavesTheMarkerOnce`: always throws: 6 calls, the log has exactly one line `EMAIL_DELIVERY_FAILURE type=withdrawal-customer order=N-1`.
  - `callerDoesNotWaitForTheMailServer`: `send` waits on a latch (at most 10 s): the call returns while the latch is closed; open it, `verify(sender, timeout(5000)).send(any(SimpleMailMessage.class))`. This is the proof that the proxy works.
- [ ] Step 2: run `EmailServiceTest,ReliableMailIntegrationTest`, expect FAIL. Step 3: implement.
```java
@Value("${enunas.mail.retry-delay}")
private Duration retryDelay;

private void retry(String type, String reference, Runnable send) {
    try {
        new RetryTemplate(retryPolicy(retryDelay)).invoke(send);
    } catch (Exception e) {
        log.error("EMAIL_DELIVERY_FAILURE type={} order={} reason={}", type, reference, e.getMessage());
    }
}
// retryPolicy: RetryPolicy.builder().maxRetries(5).delay(first).multiplier(3).maxDelay(Duration.ofMinutes(3)).build()
```
  - `sendPlainTextEmailReliably` only calls `retry(type, reference, () -> sendPlainTextEmail(to, subject, content))`. The self-call is fine: `sendPlainTextEmail` has no annotation.
  - application.yaml: `enunas.mail.retry-delay: 10s`; `spring.task.execution.shutdown.await-termination: true` and `await-termination-period: 30s`, otherwise every deploy cuts off a mail that is just being sent (today the request itself waits for it).
  - application-test.yaml: `enunas.mail.retry-delay: 1ms`, otherwise tests without a mail server fill the shared pool with sleeping threads.
- [ ] Step 4: run the two classes plus the image processing tests (same pool), expect PASS. Commit `feat: important mails are sent in the background and tried again`

### Task 3: Complete receipt, name in the lookup
**Files:** Modify B`withdrawal/WithdrawalLookupDto.java`, `WithdrawalReceivedEvent.java`, `WithdrawalService.java` (`submit`, `lookup`), `WithdrawalEmailListener.java`, B`brandpartner/BrandReturnAddress.java` (constant `UNAVAILABLE`). Test: T`order/integration/WithdrawalLookupIntegrationTest.java`, `WithdrawalSubmitIntegrationTest.java`, T`withdrawal/WithdrawalEmailListenerTest.java`.
**Produces:**
```java
public record WithdrawalLookupDto(String orderNumber, String customerName, List<WithdrawalItemDto> items) {}
public record WithdrawalReceivedEvent(String customerEmail, String customerName, String orderNumber, Instant receivedAt,
                                      String note, List<Line> lines) {
    public record Line(String description, String brandName, String brandEmail, WithdrawalItemDto.Status status,
                       String returnAddress) {}   // null while the brand has not shipped
}
// WithdrawalService
private static String customerName(Order order)   // first and last name of the shipping address; null without one
```
**Receipt** (subject unchanged `Eingangsbestätigung deines Widerrufs`; `{when}` is today's format `dd.MM.yyyy HH:mm Uhr`, Berlin):
```
Wir haben deinen Widerruf zu Bestellung {n} am {when} erhalten.

Name: John Doe
E-Mail: customer@it.local

Betroffene Artikel:

BrandA
- Hemd (Black, M) × 2
Rücksendeadresse:
{address}

BrandB
- Hose (Black, M) × 1
Noch nicht versendet, wir fragen bei der Marke nach.

Deine Anmerkung:
{note}
```
Without a name or a note its lines are left out, never `null`. The address appears for SHIPPED and DELIVERED. NOT_SHIPPED gets the website's own words (`withdrawalCopy.status.NOT_SHIPPED`), because an address there would ask for goods nobody has; if the brand enters a parcel later, the existing mail "war schon unterwegs" brings the address. All items of one brand always have the same status (`brandShipped` and `deliveredAt`), so one address per brand block is right.
- [ ] Step 1: failing tests.
  - Lookup: `lookup_returnsTheNameOfTheOrder`: `customerName` is `John Doe`. The 404 for an unknown order and for a wrong e-mail stays identical and has no name (existing test).
  - `receipt_isComplete`: delivered order; brand A with return address `Lager A, Lagerweg 2, 20095 Hamburg, DE` by `UPDATE brand_partners SET return_recipient, return_street, return_postal_code, return_city, return_country`, brand B with `address_street, address_postal_code, address_city` only; withdraw a1 (quantity 2) and b1, note `Zu groß <b>`: the mail to `customer@it.local` contains name, e-mail, order number, Berlin time, `× 2`, both addresses, each after its own brand name, and the note word for word. It does not name a2.
  - `brandWithoutAddress_namesInfoMail`: only `address_country` set: contains `Bitte schreib uns an info@enunas.com. Wir nennen dir die Rücksendeadresse.`, no half address.
  - `notShipped_namesNoAddress`: brand A has an address, not shipped: receipt contains `wir fragen bei der Marke nach`, not the street.
  - `noNote_noName_leaveNoEmptyLines` (unit, listener): contains neither `null` nor `Anmerkung` nor `Name:`.
  - `receiptCannotBeQueued_brandAndAdminMailsStillGoOut` (unit): `sendPlainTextEmailReliably` throws `TaskRejectedException`: nothing thrown, the other two mails sent, marker logged.
- [ ] Step 2: run, expect FAIL. Step 3: implement.
  - `submit`: `BrandReturnAddress a = BrandReturnAddress.of(brand)`; `returnAddress = status == NOT_SHIPPED ? null : a.isRoutable() ? a.formatted() : BrandReturnAddress.UNAVAILABLE`. Read everything inside the transaction, the event carries only text.
  - `BrandReturnAddress.UNAVAILABLE` becomes `Bitte schreib uns an info@enunas.com. Wir nennen dir die Rücksendeadresse.` (was "Bitte kontaktiere den Verkäufer ..."; Enunas is the seller). The account and the address mail show it too.
  - Listener: the customer mail goes through `sendPlainTextEmailReliably("withdrawal-customer", n, ...)` inside the same null check and try/catch as `send`. Group by brand in a `LinkedHashMap`. Brand and admin mails stay as they are.
- [ ] Step 4: allowed changes in old tests: `WithdrawalEmailListenerTest` builds the event with the new fields and expects the customer mail on the new method, same recipient and subject; in `WithdrawalSubmitIntegrationTest` the helpers `sentSubjects` and `bodyOfSubjectStartingWith` read both methods. No assertion changes. Run all `Withdrawal*` tests, expect PASS. Commit `feat: the withdrawal receipt is complete and is tried again`

### Task 4: Texts that contradict the terms
**Files:** Modify R`email/templates/return-approved.html`, `account-erased.html`, B`order/ReturnApprovedEmailListener.java`, `RefundCompletedEmailListener.java`. Test: T`user/EmailTemplatesTest.java`, create T`order/ReturnMailTextTest.java` (mocked `EmailService`, real templates, like `OrderEmailImageTest`).

| Place | New text |
|---|---|
| Subject, return approved | `Rücksendeadresse von {brand} für Bestellung {n}` |
| `title:` | `Rücksendeadresse` |
| `preheader:` | `Hierhin sendest du die Artikel von {{brand}} aus Bestellung {{orderNumber}}.` |
| h1 | `So sendest du deine Artikel zurück.` |
| Text | `Es geht um deine Artikel von <strong>{{brand}}</strong> aus Bestellung <strong style="white-space:nowrap">{{orderNumber}}</strong>. Bitte sende sie an die Adresse unten.` (keep the `<strong>`: `longWordsWrapInBodyText` needs it) |
| Missing brand name, both listeners | `der Marke` instead of `dem Verkäufer` |
| account-erased, second paragraph | `Bestell- und Rechnungsdaten bewahren wir auf, solange das Gesetz es verlangt (§ 147 AO, § 257 HGB). Sie werden ausschließlich zu diesem Zweck vorgehalten und danach gelöscht.` |

- [ ] Step 1: failing tests. `returnApproved_doesNotSayApproved`: subject as above for `BrandA` and `N-1`; html (unescaped) contains `So sendest du deine Artikel zurück.`, not `genehmigt`. `missingBrandName_isNeverCalledSeller`: both listeners with brand null: contains `der Marke`, not `Verkäufer`. `accountErased_namesNoFixedYears`: contains `solange das Gesetz es verlangt (§ 147 AO, § 257 HGB)`, not `zehn Jahre`.
- [ ] Step 2: run, FAIL. Step 3: change the texts. Step 4: run `EmailTemplatesTest,ReturnMailTextTest,Return*`, PASS. Look at both mails with `-DemailPreviewDir`. Commit `fix: return and deletion mails match the terms`

After Task 4: all `withdrawal`, `order`, `user`, `discount` tests; report; one review plus TEST-CHECK (legal duty). The coordinator writes the state into ISS-0067 (not live).

## What GUARD-1 may move
`OrderService`, `OrderItemCancellationService` and `ReturnRefundService` change; B3 edits none of them. `RefundCompletedEmailListener` is not in GUARD-1's list. The webhook then also calls new alert code, without effect here.

## Grilled
- Two submits at once: the order lock lets one through, the other gets 409, so one receipt.
- Old orders: a shipping address without a name gives null; stored returns build their address text anew, so the new `UNAVAILABLE` text also shows there. Intended.
- Rights: the lookup now shows the customer's name to whoever knows order number and e-mail. Wanted by § 356a and the website; the rate limit `withdrawal` (10 in 15 minutes) stays.
- The note goes only to the buyer's stored address, as plain text, at most 1000 characters. No HTML to escape.
- A mail server that accepts the mail and then times out can lead to two receipts. Accepted.
- Eight mails waiting at the same time fill the shared pool and delay image processing for some minutes. Accepted, only during a mail outage.

## Left out
Outbox table and job, designed HTML receipt, return number in the receipt (the website shows it, the address mail repeats it), late and unpaid withdrawals (LEGAL 5, 6), better brand and admin mails (withdrawal Task 4; B6 corrects the admin line).

## Questions
- Lawyer (does not block): the whole receipt, and whether "Noch nicht versendet, wir fragen bei der Marke nach" is enough for goods that were not sent. Recommendation: build it like this and show the lawyer the mail.
