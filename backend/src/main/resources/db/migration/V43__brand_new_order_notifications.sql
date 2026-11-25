-- Brand partners get an email for every paid order containing their items; this lets a brand
-- switch that off. Default TRUE so existing brands keep being told about orders they must ship.
ALTER TABLE brand_partners ADD COLUMN notify_new_orders BOOLEAN NOT NULL DEFAULT TRUE;
