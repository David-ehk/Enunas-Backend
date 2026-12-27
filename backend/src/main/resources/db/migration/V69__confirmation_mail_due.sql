-- True from the order until its confirmation mail, which goes out once the payment is confirmed, has reached
-- the mail server. FALSE for every order placed before this version: those got the mail with the order.
ALTER TABLE payments ADD COLUMN confirmation_mail_due BOOLEAN NOT NULL DEFAULT FALSE;
