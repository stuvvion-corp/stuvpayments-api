-- Dirección del aviso de privacidad de la organización. Vacía: no lo ha indicado.
ALTER TABLE charge_settings ADD COLUMN privacy_url text NOT NULL DEFAULT '';
CREATE INDEX payment_receipt_failed ON payment_receipt (org_id, at) WHERE next_attempt_at IS NULL AND sent_at IS NULL;
