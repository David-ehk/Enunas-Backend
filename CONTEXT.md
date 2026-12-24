# Enunas

Enunas is a marketplace for independent streetwear brands. Brands sell their products through one
shared storefront, and Enunas publishes editorial content that makes those brands findable in
search engines and AI answers.

## Language

### Marketplace

**Brand**:
An independent label that sells its products on Enunas after being approved.
_Avoid_: Vendor, seller, shop

**Active brand**:
A Brand whose approval is current, and the only kind the storefront may show to visitors.
_Avoid_: Approved brand, live brand

**Storefront**:
Everything a logged-out visitor can see and browse on Enunas.
_Avoid_: Shop frontend, public site

**Storefront-visible product**:
A product of an Active brand that the storefront may show right now; anything else is hidden from visitors even when linked.
_Avoid_: Public product, active product

### Editorial

**Article**:
An editorial page written by the Enunas team and published on the blog; always either a Brand story or a Guide.
_Avoid_: Blog post, post, story (on its own)

**Brand story**:
An Article that gives depth to one Brand: its origin, philosophy and how it makes things.
_Avoid_: Brand blog, brand profile (that is the Brand's own page)

**Guide**:
An Article that answers a general streetwear question and may mention several Brands or none.
_Avoid_: Blog post, listicle

**Summary**:
The one or two sentences at the top of an Article that answer its question directly.
_Avoid_: Teaser, excerpt, intro

**FAQ**:
The question-and-answer pairs attached to an Article, each answer short enough to be quoted on its own.
_Avoid_: Q&A

**Draft**:
An Article that is not visible on the storefront.

**Published**:
An Article that is visible on the storefront.
_Avoid_: Live, online

**Slug**:
The readable name in an Article's (or Brand's, or product's) URL; an Article's slug never changes once it has been published.
_Avoid_: Permalink, handle, URL key

### Media

**Media**:
Images and videos uploaded for products, Brands or Articles.
_Avoid_: Assets, files

**Confirmed media**:
Uploaded Media that the platform has accepted as belonging to its product, Brand or Article; unconfirmed uploads are discarded after a day.
_Avoid_: Saved upload, finished upload

### Money

**Payout hold**:
The 7 days a Brand's share of a paid order waits before it can be paid out; the nightly release moves what is left after refunds to the payable balance.
_Avoid_: Escrow, delay

**Reversal**:
The ledger row that takes back a Brand's share when money is refunded. While the order is still in the Payout hold, the Reversal waits in the hold too and is released with it; after the release it is taken from the payable balance, then becomes debt.
_Avoid_: Negative payment, chargeback (a chargeback is the bank's, not ours)

**Shipping reversal**:
A Reversal of shipping money. Today recognised by the `:SHIPPING` suffix of its reference (see ISS-0052).
