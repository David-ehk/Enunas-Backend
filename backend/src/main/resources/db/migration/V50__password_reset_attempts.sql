-- Wrong reset-code tries per account (ISS-0029): the code is burned after 5.
-- Existing plain-text codes become unusable once codes are compared as BCrypt hashes,
-- so clear them; affected users simply request a new code.
ALTER TABLE users
    ADD COLUMN password_reset_attempts INT NOT NULL DEFAULT 0;
UPDATE users SET password_reset_token = NULL, password_reset_expires_at = NULL
WHERE password_reset_token IS NOT NULL;
