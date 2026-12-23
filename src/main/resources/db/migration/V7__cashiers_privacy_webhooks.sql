-- Personas y claves de API que pueden registrar pagos en caja. Nadie salvo el propietario, hasta que él lo autorice.
CREATE TABLE cashier_member (
    org_id     uuid NOT NULL,
    user_id    text NOT NULL,
    active     boolean NOT NULL,
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (org_id, user_id)
);
ALTER TABLE api_key ADD COLUMN can_record_payments boolean NOT NULL DEFAULT false;

-- Eliminación de datos personales. erase_on: se pidió, pero el cobro tuvo pagos y se conserva hasta esa fecha.
ALTER TABLE obligation ADD COLUMN erase_on date;
ALTER TABLE obligation ADD COLUMN erased_at timestamptz;
CREATE INDEX obligation_erase_on ON obligation (erase_on) WHERE erase_on IS NOT NULL;
CREATE INDEX obligation_payer_email ON obligation (org_id, lower(payer_email));
CREATE INDEX obligation_buyer ON obligation (org_id, buyer_id) WHERE buyer_id IS NOT NULL;

-- Una firma sigue sin poder cambiarse. Lo único permitido es vaciarla; queda su huella SHA-256.
CREATE OR REPLACE FUNCTION signature_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.signer_name = '' AND NEW.signer_document = '' AND NEW.statement = '' AND length(NEW.image) = 0
        AND (NEW.id, NEW.org_id, NEW.obligation_id, NEW.evidence_hash, NEW.captured_by, NEW.captured_at) IS NOT DISTINCT FROM (OLD.id, OLD.org_id, OLD.obligation_id, OLD.evidence_hash, OLD.captured_by, OLD.captured_at)
    THEN RETURN NEW; END IF;
    RAISE EXCEPTION 'signatures cannot be changed';
END $$;

-- Avisos al sistema de la organización.
CREATE TABLE webhook (
    org_id        uuid PRIMARY KEY,
    url           text NOT NULL,
    secret_cipher text NOT NULL,
    active        boolean NOT NULL,
    updated_by    text NOT NULL,
    updated_at    timestamptz NOT NULL
);

-- Se anota en la misma transacción que el pago y se envía después.
CREATE TABLE webhook_delivery (
    id              uuid PRIMARY KEY,
    org_id          uuid NOT NULL,
    obligation_id   uuid REFERENCES obligation,
    type            text NOT NULL,
    payload         text NOT NULL,
    created_at      timestamptz NOT NULL,
    attempts        int NOT NULL,
    -- Código HTTP del último intento; 0 si no hubo respuesta.
    last_status     int,
    delivered_at    timestamptz,
    -- NULL: entregado o abandonado.
    next_attempt_at timestamptz
);
CREATE INDEX webhook_delivery_due ON webhook_delivery (next_attempt_at) WHERE next_attempt_at IS NOT NULL;
CREATE INDEX webhook_delivery_org ON webhook_delivery (org_id, created_at DESC);
CREATE INDEX webhook_delivery_obligation ON webhook_delivery (obligation_id);
