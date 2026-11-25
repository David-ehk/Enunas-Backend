-- The return window is a fixed 14 days platform-wide (AGB, storefront and mails all say 14);
-- brands could previously set 0-30 per product. Normalise existing products to match.
UPDATE products SET return_period_days = 14 WHERE return_period_days <> 14;
