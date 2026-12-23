-- Correo que confirma cada pago o devolución a quien pagó. Se anota en la misma transacción que el pago y se envía después.
CREATE TABLE payment_receipt (
    id              uuid PRIMARY KEY,
    org_id          uuid NOT NULL,
    obligation_id   uuid NOT NULL REFERENCES obligation,
    payment_id      uuid NOT NULL REFERENCES payment,
    refund          boolean NOT NULL,
    amount_cents    bigint NOT NULL,
    channel         text NOT NULL,
    -- Transacción de Nuvei y autorización del banco; en caja, vacía y el número de recibo.
    provider_tx     text,
    authorization_code text,
    at              timestamptz NOT NULL,
    attempts        int NOT NULL,
    sent_at         timestamptz,
    -- NULL: enviado o abandonado.
    next_attempt_at timestamptz,
    UNIQUE (payment_id, refund)
);
CREATE INDEX payment_receipt_due ON payment_receipt (next_attempt_at) WHERE next_attempt_at IS NOT NULL;
