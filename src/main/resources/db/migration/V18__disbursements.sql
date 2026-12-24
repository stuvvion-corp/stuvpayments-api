-- STUV DISBURSE: órdenes de pago que la organización ejecuta en su banco. Aquí no se mueve dinero.
CREATE TABLE disbursement_batch (
    id          uuid PRIMARY KEY,
    org_id      uuid NOT NULL,
    name        text NOT NULL,
    status      text NOT NULL CHECK (status IN ('DRAFT','APPROVED','PAID','CANCELLED')),
    item_count  int NOT NULL,
    total_cents bigint NOT NULL,
    created_by  text NOT NULL,
    created_at  timestamptz NOT NULL,
    approved_by text,
    approved_at timestamptz,
    updated_by  text NOT NULL,
    updated_at  timestamptz NOT NULL
);
CREATE INDEX disbursement_batch_org ON disbursement_batch (org_id, created_at DESC);

CREATE TABLE disbursement_item (
    batch_id     uuid NOT NULL REFERENCES disbursement_batch,
    line         int NOT NULL,
    org_id       uuid NOT NULL,
    name         text NOT NULL,
    -- Cifrados: documento y número de cuenta.
    document     text NOT NULL,
    bank         text NOT NULL,
    account_type text NOT NULL,
    account      text NOT NULL,
    amount_cents bigint NOT NULL CHECK (amount_cents > 0),
    concept      text NOT NULL,
    status       text NOT NULL CHECK (status IN ('PENDING','PAID','REJECTED')),
    detail       text,
    PRIMARY KEY (batch_id, line)
);
