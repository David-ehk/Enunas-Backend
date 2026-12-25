-- A brand code works only while Enunas has approved it. Existing brand codes start as waiting: a code
-- the admin switched off cannot be told apart from one the brand switched off. Admin codes need no approval.
ALTER TABLE discount_codes
    ADD COLUMN approval_status  varchar(16) NOT NULL DEFAULT 'WAITING'
        CHECK (approval_status IN ('WAITING', 'APPROVED', 'REJECTED', 'BLOCKED')),
    ADD COLUMN rejection_reason varchar(1000),
    ADD COLUMN version          bigint NOT NULL DEFAULT 0;
UPDATE discount_codes SET approval_status = 'APPROVED' WHERE type = 'ADMIN';
