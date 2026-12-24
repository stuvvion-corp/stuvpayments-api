-- Cuándo se descargó la orden para el banco: descargarla otra vez pide confirmarlo, para no pagar dos veces.
ALTER TABLE disbursement_batch ADD COLUMN exported_at timestamptz;

-- Quien prepara una orden no la aprueba, salvo que el propietario lo permita (organizaciones de una sola persona).
CREATE TABLE disbursement_settings (
    org_id        uuid PRIMARY KEY,
    self_approval boolean NOT NULL,
    updated_by    text NOT NULL,
    updated_at    timestamptz NOT NULL
);
