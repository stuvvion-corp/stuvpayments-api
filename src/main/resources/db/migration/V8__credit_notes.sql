-- Nota de crédito de una factura cuyo pago se devolvió. Misma cola que las facturas: la solicitud se guarda antes de enviarla y se repite igual.
CREATE TABLE credit_note (
    payment_id           uuid PRIMARY KEY REFERENCES invoice,
    org_id               uuid NOT NULL,
    status               text NOT NULL CHECK (status IN ('PENDING','SENT','AUTHORIZED','REJECTED','NOT_ALLOWED')),
    request              text,
    -- Cambia al volver a emitir una rechazada: forma parte de la clave de idempotencia.
    revision             int NOT NULL,
    external_id          uuid,
    access_key           text,
    authorization_number text,
    authorized_at        timestamptz,
    last_error           text,
    attempts             int NOT NULL,
    -- NULL: no hay nada que hacer hasta que alguien intervenga.
    next_attempt_at      timestamptz,
    created_at           timestamptz NOT NULL,
    updated_at           timestamptz NOT NULL
);
CREATE INDEX credit_note_due ON credit_note (next_attempt_at) WHERE next_attempt_at IS NOT NULL;
-- Facturas a las que les falta la nota.
CREATE INDEX invoice_without_credit_note ON invoice (refunded_at) WHERE status = 'AUTHORIZED' AND refunded_at IS NOT NULL AND credit_note IS NULL;
