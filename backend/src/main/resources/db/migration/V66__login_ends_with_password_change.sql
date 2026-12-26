-- Tokens issued before this moment are refused. Null (all existing users): every unexpired token stays valid.
ALTER TABLE users ADD COLUMN tokens_valid_from TIMESTAMPTZ;
