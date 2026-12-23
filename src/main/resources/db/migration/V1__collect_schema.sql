-- STUV COLLECT. Toda fila lleva org_id. Importes en centavos de USD. No se guarda ningún dato de tarjeta.

-- Afiliación de cada cliente a Nuvei, con su propio RUC y sus propias credenciales.
CREATE TABLE nuvei_account (
    id             uuid PRIMARY KEY,
    org_id         uuid NOT NULL UNIQUE,
    display_name   text NOT NULL,
    environment    text NOT NULL CHECK (environment IN ('TEST','LIVE')),
    app_code       text NOT NULL,
    app_key_cipher text NOT NULL,
    enabled        boolean NOT NULL,
    updated_at     timestamptz NOT NULL
);

CREATE TABLE obligation (
    id              uuid PRIMARY KEY,
    org_id          uuid NOT NULL,
    reference       text NOT NULL,
    public_token    text NOT NULL UNIQUE,
    idempotency_key text NOT NULL,
    request_hash    text NOT NULL,
    payer_name      text NOT NULL,
    payer_email     text NOT NULL,
    concept         text NOT NULL,
    amount_cents    bigint NOT NULL CHECK (amount_cents > 0),
    vat_percent     numeric(5,2) NOT NULL CHECK (vat_percent >= 0 AND vat_percent < 100),
    due_date        date,
    status          text NOT NULL CHECK (status IN ('PENDING','PAID','CANCELLED','REFUNDED')),
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    UNIQUE (org_id, reference),
    UNIQUE (org_id, idempotency_key)
);
CREATE INDEX obligation_list ON obligation (org_id, created_at DESC, id DESC);

-- Cada enlace pedido a Nuvei. Su id viaja como dev_reference. Solo uno abierto por obligación: dos enlaces vivos permitirían pagar dos veces.
CREATE TABLE payment_link (
    id            uuid PRIMARY KEY,
    org_id        uuid NOT NULL,
    obligation_id uuid NOT NULL REFERENCES obligation,
    url           text,
    status        text NOT NULL CHECK (status IN ('OPEN','CLOSED')),
    created_at    timestamptz NOT NULL,
    expires_at    timestamptz NOT NULL
);
CREATE UNIQUE INDEX payment_link_one_open ON payment_link (obligation_id) WHERE status = 'OPEN';

-- Avisos auténticos de Nuvei, solo con los campos necesarios (sin correo ni datos de tarjeta).
CREATE TABLE provider_notice (
    id            uuid PRIMARY KEY,
    org_id        uuid NOT NULL,
    provider_tx   text NOT NULL,
    status        int NOT NULL,
    status_detail int,
    dev_reference text,
    amount_cents  bigint,
    received_at   timestamptz NOT NULL
);
CREATE INDEX provider_notice_tx ON provider_notice (org_id, provider_tx);

-- Transacción aprobada. excess = dinero recibido sin obligación pendiente que cubrir: hay que devolverlo.
CREATE TABLE payment (
    id                 uuid PRIMARY KEY,
    org_id             uuid NOT NULL,
    obligation_id      uuid NOT NULL REFERENCES obligation,
    link_id            uuid NOT NULL REFERENCES payment_link,
    provider_tx        text NOT NULL,
    authorization_code text,
    amount_cents       bigint NOT NULL CHECK (amount_cents > 0),
    excess             boolean NOT NULL,
    status             text NOT NULL CHECK (status IN ('APPROVED','REVERSED')),
    approved_at        timestamptz NOT NULL,
    reversed_at        timestamptz,
    settled_at         timestamptz,
    net_cents          bigint,
    UNIQUE (org_id, provider_tx)
);
CREATE UNIQUE INDEX payment_one_per_obligation ON payment (obligation_id) WHERE NOT excess;

CREATE INDEX payment_unsettled ON payment (org_id, approved_at) WHERE settled_at IS NULL AND status = 'APPROVED';

-- Bandeja de diferencias: lo que necesita una persona.
CREATE TABLE incident (
    id            uuid PRIMARY KEY,
    org_id        uuid NOT NULL,
    kind          text NOT NULL,
    provider_tx   text NOT NULL,
    obligation_id uuid REFERENCES obligation,
    detail        text NOT NULL,
    created_at    timestamptz NOT NULL,
    resolved_at   timestamptz,
    resolved_by   text,
    resolution    text,
    UNIQUE (org_id, kind, provider_tx)
);
CREATE INDEX incident_open ON incident (org_id, created_at) WHERE resolved_at IS NULL;

-- Registro contable informativo de doble partida: no representa dinero en poder de STUVVION.
CREATE TABLE ledger_entry (
    id          uuid PRIMARY KEY,
    org_id      uuid NOT NULL,
    kind        text NOT NULL,
    source_id   uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    UNIQUE (org_id, kind, source_id)
);
CREATE TABLE ledger_line (
    entry_id uuid NOT NULL REFERENCES ledger_entry,
    account  text NOT NULL,
    debit    bigint NOT NULL CHECK (debit >= 0),
    credit   bigint NOT NULL CHECK (credit >= 0),
    PRIMARY KEY (entry_id, account),
    CHECK ((debit = 0) <> (credit = 0))
);

CREATE FUNCTION ledger_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'ledger rows cannot be changed: post a reversing entry'; END $$;
CREATE TRIGGER ledger_entry_immutable BEFORE UPDATE OR DELETE ON ledger_entry FOR EACH ROW EXECUTE FUNCTION ledger_immutable();
CREATE TRIGGER ledger_line_immutable BEFORE UPDATE OR DELETE ON ledger_line FOR EACH ROW EXECUTE FUNCTION ledger_immutable();

-- Al confirmar la transacción, todo asiento debe tener líneas y cuadrar.
CREATE FUNCTION ledger_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE entry uuid; d bigint; c bigint;
BEGIN
    IF TG_TABLE_NAME = 'ledger_entry' THEN entry := NEW.id; ELSE entry := NEW.entry_id; END IF;
    SELECT coalesce(sum(debit), 0), coalesce(sum(credit), 0) INTO d, c FROM ledger_line WHERE entry_id = entry;
    IF d = 0 OR d <> c THEN RAISE EXCEPTION 'ledger entry % is not balanced (% / %)', entry, d, c; END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER ledger_entry_balanced AFTER INSERT ON ledger_entry DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION ledger_balanced();
CREATE CONSTRAINT TRIGGER ledger_line_balanced AFTER INSERT ON ledger_line DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION ledger_balanced();

-- Archivo de liquidación importado y el resultado de cada línea.
CREATE TABLE settlement_import (
    id          uuid PRIMARY KEY,
    org_id      uuid NOT NULL,
    file_hash   text NOT NULL,
    imported_by text NOT NULL,
    imported_at timestamptz NOT NULL,
    UNIQUE (org_id, file_hash)
);
CREATE TABLE settlement_line (
    import_id   uuid NOT NULL REFERENCES settlement_import,
    line_no     int NOT NULL,
    provider_tx text NOT NULL,
    gross_cents bigint NOT NULL,
    net_cents   bigint NOT NULL,
    paid_on     date NOT NULL,
    result      text NOT NULL,
    PRIMARY KEY (import_id, line_no)
);
