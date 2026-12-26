-- Two overlapping generations could each create a brand's payouts, and both would be sent. At most one open
-- payout per brand and type. Fails if such duplicates already exist: check before the deploy.
CREATE UNIQUE INDEX uq_payout_open ON payouts (brand_partner_id, type) WHERE status IN ('PENDING', 'APPROVED');
