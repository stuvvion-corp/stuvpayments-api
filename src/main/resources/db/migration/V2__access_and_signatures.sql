-- Horario de acceso. user_id = '*': regla general de la organización. Sin regla no hay restricción. Al propietario nunca se le aplica.
CREATE TABLE access_schedule (
    org_id     uuid NOT NULL,
    user_id    text NOT NULL,
    time_zone  text NOT NULL,
    -- Franjas "día|desde|hasta" separadas por coma, con día de 1 (lunes) a 7 (domingo). Vacío: sin acceso. NULL: regla retirada (la aplicación no puede borrar filas).
    windows    text,
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (org_id, user_id)
);

-- Firma manuscrita capturada en pantalla. Prueba de conformidad; no es la firma electrónica con certificado de la ley ecuatoriana.
CREATE TABLE signature (
    id              uuid PRIMARY KEY,
    org_id          uuid NOT NULL,
    obligation_id   uuid NOT NULL REFERENCES obligation,
    signer_name     text NOT NULL,
    signer_document text NOT NULL,
    statement       text NOT NULL,
    image           bytea NOT NULL,
    -- SHA-256 de todo lo anterior: permite comprobar después que nada cambió.
    evidence_hash   text NOT NULL,
    captured_by     text NOT NULL,
    captured_at     timestamptz NOT NULL
);
CREATE INDEX signature_obligation ON signature (org_id, obligation_id, captured_at);

CREATE FUNCTION signature_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'signatures cannot be changed'; END $$;
CREATE TRIGGER signature_immutable BEFORE UPDATE OR DELETE ON signature FOR EACH ROW EXECUTE FUNCTION signature_immutable();
