-- Datos para la factura, si no va a consumidor final.
ALTER TABLE obligation ADD COLUMN buyer_id_type text CHECK (buyer_id_type IN ('RUC','CEDULA','PASSPORT','FOREIGN'));
ALTER TABLE obligation ADD COLUMN buyer_id text;
ALTER TABLE obligation ADD COLUMN buyer_name text;
ALTER TABLE obligation ADD COLUMN buyer_address text;
ALTER TABLE obligation ADD CONSTRAINT buyer_complete CHECK ((buyer_id_type IS NULL) = (buyer_id IS NULL) AND (buyer_id_type IS NULL) = (buyer_name IS NULL));

CREATE TABLE invoicing_settings (
    org_id            uuid PRIMARY KEY,
    enabled           boolean NOT NULL,
    -- Punto de emisión de Facturación y su descripción cuando se eligió.
    emission_point_id uuid NOT NULL,
    emission_point    text NOT NULL,
    updated_by        text NOT NULL,
    updated_at        timestamptz NOT NULL
);

-- Factura de un pago. Se anota en la misma transacción que el pago y se envía después: si Facturación falla, el pago no se pierde.
CREATE TABLE invoice (
    payment_id           uuid PRIMARY KEY REFERENCES payment,
    org_id               uuid NOT NULL,
    obligation_id        uuid NOT NULL UNIQUE REFERENCES obligation,
    reference            text NOT NULL,
    payer_name           text NOT NULL,
    amount_cents         bigint NOT NULL,
    channel              text NOT NULL,
    status               text NOT NULL CHECK (status IN ('PENDING','NEEDS_DATA','SENT','AUTHORIZED','REJECTED','CANCELLED')),
    -- Solicitud exacta, guardada antes de enviarla: si se corta la respuesta, se repite igual y Facturación no emite otra.
    request              text,
    -- Cambia al corregir una factura rechazada: forma parte de la clave de idempotencia.
    revision             int NOT NULL,
    total_cents          bigint,
    external_id          uuid,
    access_key           text,
    authorization_number text,
    authorized_at        timestamptz,
    last_error           text,
    attempts             int NOT NULL,
    -- NULL: no hay nada que hacer hasta que alguien intervenga.
    next_attempt_at      timestamptz,
    refunded_at          timestamptz,
    credit_note          text,
    created_at           timestamptz NOT NULL,
    updated_at           timestamptz NOT NULL
);
CREATE INDEX invoice_due ON invoice (next_attempt_at) WHERE next_attempt_at IS NOT NULL;
CREATE INDEX invoice_attention ON invoice (org_id, created_at DESC)
    WHERE status IN ('NEEDS_DATA','REJECTED') OR (refunded_at IS NOT NULL AND credit_note IS NULL);
