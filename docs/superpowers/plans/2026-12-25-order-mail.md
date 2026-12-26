# B2: The Order Mail Accepts the Order

> One fresh builder. Superpowers: test-driven-development, verification-before-completion. Ponytail level full. This file is enough; no other plan is needed.

**Goal:** right after every order the customer gets one mail that accepts it and carries everything § 312f BGB asks for: terms and withdrawal instruction with model form as PDFs, delivery time, material, payment method, seller, warranty notice.
**Design:** today's mail, sent earlier. `PaymentRepository.attachTransactionId` changes the row for exactly one caller, checkout or webhook. Whoever gets 1 sends the mail. The mail at PAID goes. No outbox, no job, no migration, no text copies in Java.
**Read from** backend 47d0e5e, website e09fe45. Nothing was run. Find methods by name. B = `backend/src/main/java/com/enunas/backend/`, T = `backend/src/test/java/com/enunas/backend/`, R = `backend/src/main/resources/`.
**Tests:** only `W/mvnt.sh <-Dtest value>`. Copy this file to `docs/superpowers/plans/2026-12-25-order-mail.md` in the first commit. No push, no deploy.

## Needed before the start
1. **B3 is committed** (plan-b3-withdrawal-receipt.md): `EmailService.retry(type, reference, Runnable)` and `@Async sendPlainTextEmailReliably` exist. If not: stop.
2. **Website package W1 is committed and reviewed.** Exactly this is needed, as one commit id:
   - `/agbs` § 2 to § 4 without bank transfer, also in the list of payment methods. These sentences must stay, because the mail repeats them: § 2 acceptance by mail; § 3 "Kommt die Zahlung nicht zustande, weil Sie sie abbrechen oder der Zahlungsanbieter sie ablehnt, endet der Vertrag, ohne dass Ihnen Kosten entstehen."; § 4 the delivery time starts the day after the mail arrives.
   - `/agbs` `meta`: a version and date that belong to this text. `/widerrufsbelehrung`: its date. The runbook asks for the real date before the deploy: then print again (Task 2).
   - The word for the mail in the terms (see Questions, 2).
   Tasks 1 and 3 can be built before W1; only Task 2 needs it.

## Can an early mail become false if the payment fails? (checked)
Yes, as the mail is today: "Deine Bestellung ist bestätigt" and "Die Marke bereitet deine Artikel jetzt für den Versand vor" are untrue before the payment. So both go. The new text says the brand ships once the payment is confirmed, and what happens if it is not. Then every case is covered:
| Case | What the customer reads |
|---|---|
| Payment aborted, refused or expired | order mail (still true), then the existing mail "ist abgelaufen" |
| Apple Pay declined, Mollie down | no id is linked, so no order mail |
| Answer lost, paid webhook links the id | order mail from the webhook |
| Paid only after the order was cancelled | the webhook links it, but the status is CANCELLED: no order mail, only the existing refund mail |
| Last piece sold to somebody else | order mail, then the existing refund mail. Accepted by the owner, lawyer question |
| Mail server down, payment fails meanwhile | the order mail can arrive after the end; its sentence about the payment still holds |

## Global constraints
- The mail never breaks or changes an order or a payment: `OrderConfirmationMail.send` never throws.
- Send only after the link is committed. `attachTransactionId` commits its own transaction; neither `createOrder` nor `handleWebhook` is `@Transactional`. Keep it so.
- Do not put `@Transactional` on `send`: a failing query would mark the transaction rollback-only, and the commit would throw outside the try/catch, after the card was charged. Use `TransactionTemplate` inside the try.
- Build the html before the async call. Customer and brand values only through the `EmailTemplates` helpers.
- With `@MockitoBean EmailService` the async method is a synchronous mock call.
- Never weaken a test. Allowed changes are named; any other red test: stop and report.

### Task 1: Mails with attachments
**Files:** Modify B`user/EmailService.java`. Test: T`user/EmailServiceTest.java`.
**Produces:**
```java
@Async
public void sendHtmlEmailReliably(String type, String reference, String to, String subject, String html, List<String> attachments)
// = retry(type, reference, () -> sendHtmlEmail(to, subject, html, attachments))
private void sendHtmlEmail(String to, String subject, String html, List<String> attachments)
// names of files below resources/email/attachments/; the public 3-argument method calls it with List.of()
```
- [ ] Failing test `attachmentsAreRealPdfParts`: two attachments, `message.saveChanges()`: two parts `application/pdf` with these file names, content starts with `%PDF`; html and inline image still found by `part(...)`. A missing file fails (marker, no mail without its attachment). The existing test stays unchanged.
- [ ] Implement with `helper.addAttachment(name, new ClassPathResource("email/attachments/" + name))` (exists in Spring 7.0.11; the helper is already multipart). Until Task 2 a tiny PDF in `backend/src/test/resources/email/attachments/test.pdf` serves the test.
- [ ] Commit `feat: mails can carry attachments`

### Task 2: The two PDFs and the warranty image
**Files:** Create `scripts/print-legal-pdfs.cjs`, R`email/attachments/AGB-Enunas.pdf`, R`email/attachments/Widerrufsbelehrung-Enunas.pdf`, R`email/images/gesetzliche-gewaehrleistung.jpg`. No version in the file names: the version stands in the PDF, so nothing in Java can disagree with it.
- [ ] Image: byte for byte from the website, `git show <W1>:public/assets/legal/gesetzliche-gewaehrleistung.jpg` (official EU notice, 1219 x 1668, 394 KB). Do not recompress.
- [ ] PDFs: the website of commit W1 runs on localhost:3000 (the website builder or the coordinator starts it; one heavy process at a time). Then `node scripts/print-legal-pdfs.cjs http://localhost:3000 <output folder>`:
```js
// Prints the terms and the withdrawal instruction for the order mail. Run again after every change of these pages.
const { chromium } = require(process.env.PLAYWRIGHT || 'C:/dev/enunas/node_modules/@playwright/test')
const [base, out] = process.argv.slice(2)
const pages = { '/agbs': 'AGB-Enunas.pdf', '/widerrufsbelehrung': 'Widerrufsbelehrung-Enunas.pdf' }
;(async () => {
  const browser = await chromium.launch({ channel: 'chrome' })
  for (const [path, file] of Object.entries(pages)) {
    const page = await browser.newPage()
    const response = await page.goto(base + path, { waitUntil: 'load' })
    if (!response.ok()) throw new Error(path + ' answers ' + response.status())
    await page.evaluate(async () => {
      await document.fonts.ready
      document.querySelectorAll('header, footer, nextjs-portal').forEach(e => e.remove())
      // Otherwise the PDF links to localhost.
      document.querySelectorAll('a[href^="/"]').forEach(a => { a.href = 'https://www.enunas.com' + a.getAttribute('href') })
    })
    await page.pdf({ path: out + '/' + file, format: 'A4', margin: { top: '15mm', bottom: '15mm', left: '12mm', right: '12mm' } })
  }
  await browser.close()
})()
```
  Playwright 1.61.1 is in C:/dev/enunas, Chrome is installed for the user. The page's side index only shows from 1024 px, so it is not on A4.
- [ ] Check with `pdftotext` (in Git Bash) and by eye, every page. Terms: the version and date of W1, § 1 to § 10, no `überweisung` in any spelling. Instruction: 8 legal paragraphs, `Muster-Widerrufsformular` with 6 fields and the footnote, name, address, phone and e-mail of the seller. Both: no `localhost` (also `grep -a`), no menu, no cut line, under 1 MB each.
- [ ] Test `legalAttachmentsExist` in `EmailServiceTest`: both files start with `%PDF`; the image exists. Commit `feat: terms and withdrawal instruction as PDF for the order mail`, website commit in the body.

### Task 3: One order mail when the payment is linked
**Files:** Create B`order/OrderConfirmationMail.java`. Delete B`order/OrderConfirmationEvent.java`, `OrderConfirmationEmailListener.java`. Modify B`order/CheckoutService.java`, B`payment/MollieWebhookController.java`, B`order/OrderService.java` (remove `sendOrderConfirmationEmail` and its call in `confirmPaymentByWebhook`; keep the brand mail and `founderNoteService.schedule`; remove fields only this used), comments in `BrandNewOrderEvent`, `OrderItemLine`, `ShipmentConfirmedEmailListener`, R`email/templates/order-confirmation.html`, `bank-transfer-pending.html`. Test: create T`order/integration/OrderConfirmationMailIntegrationTest.java` (`@MockitoBean EmailService`, `@MockitoSpyBean PaymentProvider`, `@MockitoSpyBean EmailTemplates`).
**Produces:**
```java
@Component public class OrderConfirmationMail {
    static final List<String> ATTACHMENTS = List.of("AGB-Enunas.pdf", "Widerrufsbelehrung-Enunas.pdf");
    /** For the one caller whose attachTransactionId returned 1. Never throws. */
    public void send(Long orderId)
}
// CheckoutService: true when this call stored the id, false when the webhook had stored the same one
private boolean attachProviderPayment(Long paymentId, String providerPaymentId)
```
`send`: try { `transactionTemplate.execute` loads order, payment and shipping snapshots (`OrderShippingSnapshotRepository.findByOrderIdOrderByIdAsc`) and builds the html, or null when the status is CANCELLED; then `emailService.sendHtmlEmailReliably("order-confirmation", orderNumber, buyerEmail, "Bestellbestätigung " + n, html, ATTACHMENTS)` } catch (Exception) { log `EMAIL_DELIVERY_FAILURE type=order-confirmation order=...` }.
**Callers:** `createOrder`: directly after the try/catch around `attachProviderPayment`, only when it returned true. `handleWebhook`: where `attachTransactionId(candidate.getId(), id)` returns 1, before `apply` (if `apply` fails, Mollie's repeat finds the id stored and would never send it). The `UNLINKED_PAYMENT` branch stays as it is.

**Mail, in this order** ("proposal" = on the lawyer list):
1. Preheader `Wir nehmen deine Bestellung {{orderNumber}} an.` Order number and date as today. h1 `Danke für deine Bestellung.`
2. `Wir nehmen deine Bestellung {{orderNumber}} an. Mit dem Zugang dieser E-Mail ist der Kaufvertrag zustande gekommen.`
3. `Die Marke verschickt deine Artikel, sobald deine Zahlung bestätigt ist. Kommt die Zahlung nicht zustande, weil du sie abbrichst oder der Zahlungsanbieter sie ablehnt, endet der Vertrag, ohne dass dir Kosten entstehen. Die Lieferzeit beginnt am Tag nach dem Zugang dieser E-Mail. Sobald ein Paket unterwegs ist, schicken wir dir die Sendungsnummer.` (terms § 3 and § 4 in the du form; proposal)
4. Items: `itemRow` as today, second line `{Farbe} · Größe {M} · Material: {material} · Lieferzeit: höchstens {d} Werktage`. No material: `Material: keine Angabe der Marke`. One day: `höchstens 1 Werktag`. Brand without its own time: `Lieferzeit: 2–7 Werktage`. Same words as the checkout (`ItemFacts.tsx`). Sources: `item.getVariant().getProduct().getMaterial()`, `FlatRateShippingCostService.publicTerms(item.getBrandId()).deliveryDays()`.
5. Sums, `Versand je Marke` and `Lieferadresse` as today: move the code from the listener and from `OrderService`. New `block("Zahlungsart", ...)` from `payment.getPaymentMethod()`: `Apple Pay`, `PayPal`, for `HOSTED` `Auswahl auf der Zahlungsseite` (proposal).
6. `block("Verkäufer", ...)`: `David Emmanuel Hod Konan`, `Einzelunternehmen „Enunas“`, `Appenzellerstr. 113`, `81475 München`, `Telefon: +49 176 40484134`, `E-Mail: info@enunas.com`.
7. `paragraph("Im Anhang findest du unsere AGB und die Widerrufsbelehrung mit dem Muster-Widerrufsformular.")` (proposal), `paragraph("Gesetzliche Gewährleistung: mindestens 2 Jahre")`, then in the template the image: `src="cid:gesetzliche-gewaehrleistung.jpg"`, width 520, `width:100%;max-width:520px;height:auto`, alt `Gesetzliche Gewährleistung – harmonisierte Mitteilung der EU`.

The template's variables stay `orderNumber`, `date`, `itemsHtml`, `summaryHtml`, `extraHtml`, so `EmailTemplatesTest` needs no change. `bank-transfer-pending.html`: `bekommst du eine Bestellbestätigung und deine Bestellung wird versendet` becomes `wird deine Bestellung versendet` (safety net, the confirmation is already there).

- [ ] Step 1: failing tests. Count only `sendHtmlEmailReliably` with type `order-confirmation`; read the html through `HtmlUtils.htmlUnescape`.
  - `everyMethod_getsOneMailAtOnce` (HOSTED, PAYPAL, APPLE_PAY): order of 119.00 plus 4.99 shipping: after POST exactly one mail to `customer@it.local`, subject `Bestellbestätigung {n}`, both attachments, sentence 2, `123,99 €`, the right payment method; after two paid webhooks still one.
  - `declinedApplePay_noMail` (`PaymentDeclinedException`), `mollieDown_noMail` (`PaymentException`).
  - `webhookBeforeTheCheckout_oneMail`: inside the stubbed `createPayment` the paid webhook runs (as in `MollieWebhookControllerTest.webhookBeforeCheckoutStoresTheId_stillAnswers201`): 201, PAID, one mail.
  - `lostAnswer_paidWebhookSendsIt`: `createPayment` throws a timeout, then the paid webhook with the order number: one mail; the webhook again: still one.
  - `paidAfterTheOrderWasCancelled_noOrderMail`: as before, order set to CANCELLED first: no order mail, one refund mail.
  - `paymentFails_nothingUntrueWasSaid`: order, then webhook `expired`: first the order mail, then `ist abgelaufen`. The order mail contains `Kommt die Zahlung nicht zustande`, not `ist bestätigt.` and not `bereitet deine Artikel jetzt`.
  - `buildFails_theOrderStillSucceeds`: `render(eq("order-confirmation"), any())` throws: 201, `transaction_id` stored, marker in the log; and by webhook: 200, PAID.
  - `twoBrands`: brand A 3 days, brand B `<b>B</b>` without its own time, one item with material `100 % Baumwolle`, one without, quantity 2: `höchstens 3 Werktage`, `2–7 Werktage`, `Material: 100 % Baumwolle`, `Material: keine Angabe der Marke`, `2× `, `Versand je Marke`; the raw html has `&lt;b&gt;`, not `<b>B`.
  - `namesTheDayOfTheOrder_andShowsTheImage`: set `orders.created_at` to 2026-12-19 23:30 and `order_items.variant_snapshot_image_key` by JDBC, call `send(orderId)`: `20. Dezember 2026`, the image address.
  - `containsSellerAndWarranty`: address, phone, the image's `cid:`. `mailIsBelow100KB` with 5 items (Gmail cuts longer mails; attachments do not count).
- [ ] Step 2: run, expect FAIL. Step 3: implement.
- [ ] Step 4: allowed changes in old tests:
  - `BankTransferOrderIntegrationTest`: the helper `mails(...)` counts the subject in both html methods; all expected counts stay. In `mailsNameTheDayOfTheOrder_...` the line for `CONFIRMED` goes (now `namesTheDayOfTheOrder_...`), the brand line stays.
  - `OrderEmailImageTest`: `orderConfirmationShowsTheProductImage` and `shippingPerBrandIsListedWithGermanAmounts` test the deleted class. Move their assertions into the new class (image; `>5,00 &euro;<`, `>Kostenlos<`, no `>0,00 &euro;<`, escaped name), then delete them here. The shipping test stays.
  - `OrderEmailResilienceTest`: only its comment about the deleted listener.
  Run all `order`, `payment`, `user`, `withdrawal`, `founder` tests, expect PASS. Look at the mail with `-DemailPreviewDir`, 390 px and desktop, light and dark; is the notice readable on a phone? Commit `feat: the order mail accepts the order and carries all legal information`

After Task 3: one review plus TEST-CHECK (legal duty). For the runbook: the coordinator adds (1) print the PDFs again when the terms get their real date and after every later change; (2) release backend and website together, because the terms promise this mail; (3) an order that is linked before the deploy and paid after it gets no confirmation, so look for PENDING orders first. Update ISS-0026 (not live).

## What GUARD-1 may move
- `OrderService.java` (`validateCancellable`) and, with ISS-0073 in the same package, `refundPaymentForCancelledOrder`, which stands directly above `sendOrderConfirmationEmail`: a merge neighbour, no change in meaning.
- `MollieWebhookController`: only GUARD 2, which is not built. `MolliePaymentService`, `MockPaymentService`: `createPayment` stays. B2 needs nothing from GUARD-1.

## Grilled
- Checkout and webhook at the same time: one database UPDATE decides, the loser gets 0 and sends nothing.
- A server crash between the link and the mail loses it without a marker. Accepted with the small form (no outbox).
- The mail reads price, address and names from the order, material and delivery time from the live product, a moment after the order. Accepted.
- An admin who sets PAID by hand sends no order mail; the customer has it already.
- After the payment the customer gets no second mail; the next one is the shipping mail. The website text that promises one (`charged` in `unconfirmedView.ts`) belongs to W3.
- The public webhook cannot trigger mails at will: it needs a Mollie payment that is paid, has the right amount and names the order, and works once.

## Left out
`LegalTexts` class and text copies, the terms version as a constant, sentences about bank transfer and "zurückgelegt", the money mail (LEGAL 3b), a store of the sent mails.

## Questions (none blocks Tasks 1 and 3)
1. **Lawyer:** the rendered mail with both PDFs, the proposals above, and: may we accept at once when the last piece can still go to somebody else? Recommendation: build, show the lawyer the real mail before go-live.
2. **Owner or lawyer, before the PDF is printed:** the terms call this mail "Auftragsbestätigung", its subject says "Bestellbestätigung". Recommendation: use "Bestellbestätigung" in the terms and on the website (part of W1); the mail keeps its subject.
3. **Owner:** terms § 2 free the customer after 24 hours without this mail and promise the money back. A weekly look at `EMAIL_DELIVERY_FAILURE` is too late for that. Recommendation: for `type=order-confirmation` look every day, and send it again by hand the same day.
