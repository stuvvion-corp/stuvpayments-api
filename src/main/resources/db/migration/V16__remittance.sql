-- STUV REMITTANCE: solo tecnología. Aquí no se recibe, guarda ni mueve dinero; lo hace el operador autorizado que se conecte.
CREATE TABLE remittance_beneficiary (
    id            uuid PRIMARY KEY,
    org_id        uuid NOT NULL,
    name          text NOT NULL,
    country       text NOT NULL,
    method        text NOT NULL CHECK (method IN ('CASH_PICKUP','BANK_ACCOUNT')),
    -- Cifrados: documento y número de cuenta.
    document      text NOT NULL,
    account       text,
    created_at    timestamptz NOT NULL
);
CREATE INDEX remittance_beneficiary_org ON remittance_beneficiary (org_id, name);

CREATE TABLE remittance_quote (
    id             uuid PRIMARY KEY,
    org_id         uuid NOT NULL,
    beneficiary_id uuid NOT NULL REFERENCES remittance_beneficiary,
    direction      text NOT NULL CHECK (direction IN ('SEND','RECEIVE')),
    amount_cents   bigint NOT NULL CHECK (amount_cents > 0),
    fee_cents      bigint NOT NULL CHECK (fee_cents >= 0),
    currency       text NOT NULL,
    rate           numeric(18,6) NOT NULL,
    receive_amount numeric(18,2) NOT NULL,
    provider       text NOT NULL,
    expires_at     timestamptz NOT NULL,
    created_at     timestamptz NOT NULL
);

CREATE TABLE remittance_transfer (
    id                 uuid PRIMARY KEY,
    org_id             uuid NOT NULL,
    -- Una cotización se usa una sola vez: así un reintento no envía dos veces.
    quote_id           uuid NOT NULL UNIQUE REFERENCES remittance_quote,
    status             text NOT NULL CHECK (status IN ('CREATED','SENT','IN_TRANSIT','PAID_OUT','REJECTED','CANCELLED')),
    provider_reference text,
    created_by         text NOT NULL,
    created_at         timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL
);
CREATE INDEX remittance_transfer_org ON remittance_transfer (org_id, created_at DESC);

-- Trazabilidad: cada cambio de estado.
CREATE TABLE remittance_event (
    transfer_id uuid NOT NULL REFERENCES remittance_transfer,
    status      text NOT NULL,
    at          timestamptz NOT NULL,
    PRIMARY KEY (transfer_id, status)
);
