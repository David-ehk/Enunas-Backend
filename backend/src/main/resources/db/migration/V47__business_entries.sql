CREATE TABLE recurring_costs (
    id BIGSERIAL PRIMARY KEY,
    supplier VARCHAR(200) NOT NULL,
    category VARCHAR(30) NOT NULL,
    expected_amount NUMERIC(12,2) NOT NULL,
    vat_treatment VARCHAR(20) NOT NULL,
    vat_rate NUMERIC(5,2) NOT NULL,
    channel VARCHAR(100),
    campaign VARCHAR(200),
    description VARCHAR(500),
    first_month DATE NOT NULL,
    last_month DATE,
    active BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMP NOT NULL,
    created_by VARCHAR(255) NOT NULL
);

CREATE TABLE business_entries (
    id BIGSERIAL PRIMARY KEY,
    type VARCHAR(10) NOT NULL,
    category VARCHAR(30) NOT NULL,
    supplier VARCHAR(200) NOT NULL,
    description VARCHAR(500),
    note VARCHAR(1000),
    entry_date DATE NOT NULL,
    counting_month DATE NOT NULL,
    amount NUMERIC(12,2) NOT NULL,
    original_amount NUMERIC(12,2),
    original_currency CHAR(3),
    vat_treatment VARCHAR(20) NOT NULL,
    vat_rate NUMERIC(5,2) NOT NULL,
    vat_amount NUMERIC(12,2) NOT NULL,
    counted_amount NUMERIC(12,2) NOT NULL,
    channel VARCHAR(100),
    campaign VARCHAR(200),
    invoice_number VARCHAR(100),
    receipt_location VARCHAR(500),
    paid_privately BOOLEAN NOT NULL DEFAULT false,
    recurring_cost_id BIGINT REFERENCES recurring_costs(id),
    voided_at TIMESTAMP,
    voided_by VARCHAR(255),
    void_reason VARCHAR(500),
    created_at TIMESTAMP NOT NULL,
    created_by VARCHAR(255) NOT NULL,
    updated_at TIMESTAMP NOT NULL
);

CREATE INDEX idx_business_entries_counting_month ON business_entries (counting_month);
CREATE INDEX idx_business_entries_supplier_lower ON business_entries (lower(supplier));
CREATE UNIQUE INDEX uq_business_entries_recurring_month
    ON business_entries (recurring_cost_id, counting_month)
    WHERE recurring_cost_id IS NOT NULL AND voided_at IS NULL;

CREATE TABLE business_entry_history (
    id BIGSERIAL PRIMARY KEY,
    entry_id BIGINT NOT NULL REFERENCES business_entries(id),
    changed_at TIMESTAMP NOT NULL,
    admin_email VARCHAR(255) NOT NULL,
    action VARCHAR(10) NOT NULL,
    previous_values TEXT
);

CREATE TABLE excluded_orders (
    order_id BIGINT PRIMARY KEY REFERENCES orders(id),
    reason VARCHAR(500) NOT NULL,
    excluded_by VARCHAR(255) NOT NULL,
    excluded_at TIMESTAMP NOT NULL
);

CREATE TABLE excluded_order_log (
    id BIGSERIAL PRIMARY KEY,
    order_id BIGINT NOT NULL,
    action VARCHAR(10) NOT NULL,
    reason VARCHAR(500),
    admin_email VARCHAR(255) NOT NULL,
    at TIMESTAMP NOT NULL
);

CREATE INDEX idx_business_entry_history_entry_id ON business_entry_history (entry_id);
