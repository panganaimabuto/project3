-- Business data for the DATA_SUMMARY job type to aggregate. Deliberately
-- boring: the point is that the job does real, deterministic DB work.
CREATE TABLE sample_orders (
    id          BIGSERIAL PRIMARY KEY,
    order_ref   TEXT        NOT NULL,
    region      TEXT        NOT NULL,
    status      TEXT        NOT NULL,
    amount      NUMERIC(12,2) NOT NULL,
    placed_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_orders_status CHECK (status IN ('PLACED','SHIPPED','DELIVERED','CANCELLED'))
);

CREATE INDEX idx_orders_placed_at ON sample_orders (placed_at);
