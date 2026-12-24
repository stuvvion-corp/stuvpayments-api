-- A dónde vuelve quien paga desde una tienda en línea.
ALTER TABLE obligation ADD COLUMN return_url text;

-- Puntos de cobro con QR fijo: un local, una caja o un mostrador.
CREATE TABLE collection_point (
    id           uuid PRIMARY KEY,
    org_id       uuid NOT NULL,
    -- Encabeza la referencia de cada cobro hecho en el punto.
    code         text NOT NULL,
    name         text NOT NULL,
    branch       text NOT NULL,
    register     text NOT NULL,
    public_token text NOT NULL UNIQUE,
    concept      text NOT NULL,
    -- NULL: quien paga escribe el valor.
    amount_cents bigint CHECK (amount_cents > 0),
    vat_percent  numeric(5,2) NOT NULL,
    active       boolean NOT NULL,
    created_at   timestamptz NOT NULL,
    updated_at   timestamptz NOT NULL,
    UNIQUE (org_id, code)
);

-- Cobros iniciados desde un QR. Los que no se pagan se anulan para no inflar lo que está por cobrar.
CREATE TABLE point_charge (
    obligation_id uuid PRIMARY KEY REFERENCES obligation,
    point_id      uuid NOT NULL REFERENCES collection_point,
    org_id        uuid NOT NULL,
    created_at    timestamptz NOT NULL,
    closed_at     timestamptz
);
CREATE INDEX point_charge_recent ON point_charge (point_id, created_at);
CREATE INDEX point_charge_open ON point_charge (created_at) WHERE closed_at IS NULL;
