-- Pagos cobrados por el propio cliente (caja, transferencia): no pasan por Nuvei y no se concilian con su abono.
ALTER TABLE payment ALTER COLUMN link_id DROP NOT NULL;
ALTER TABLE payment ADD COLUMN channel text NOT NULL DEFAULT 'CARD' CHECK (channel IN ('CARD','CASH','TRANSFER','OTHER'));
ALTER TABLE payment ADD CONSTRAINT payment_link_only_card CHECK ((channel = 'CARD') = (link_id IS NOT NULL));
ALTER TABLE payment ADD COLUMN recorded_by text;
ALTER TABLE payment ADD COLUMN refund_requested_at timestamptz;

-- Día contable, según la hora de corte vigente en ese momento: cambiar el calendario no mueve lo ya registrado.
ALTER TABLE payment ADD COLUMN business_date date;
ALTER TABLE payment ADD COLUMN reversed_business_date date;
UPDATE payment SET business_date = (approved_at AT TIME ZONE 'America/Guayaquil')::date, reversed_business_date = (reversed_at AT TIME ZONE 'America/Guayaquil')::date;
ALTER TABLE payment ALTER COLUMN business_date SET NOT NULL;
CREATE INDEX payment_day ON payment (org_id, business_date);
CREATE INDEX payment_reversed_day ON payment (org_id, reversed_business_date) WHERE reversed_business_date IS NOT NULL;

CREATE TABLE collection_calendar (
    org_id        uuid PRIMARY KEY,
    cutoff        time,
    skip_weekends boolean NOT NULL,
    -- Fechas AAAA-MM-DD separadas por coma.
    holidays      text NOT NULL,
    updated_by    text NOT NULL,
    updated_at    timestamptz NOT NULL
);

-- Personas que solo consultan. active = false: vuelve a operar (la aplicación no puede borrar filas).
CREATE TABLE read_only_member (
    org_id     uuid NOT NULL,
    user_id    text NOT NULL,
    active     boolean NOT NULL,
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (org_id, user_id)
);

-- Claves para que el sistema de una entidad use la API. Solo se guarda el resumen SHA-256.
CREATE TABLE api_key (
    id         uuid PRIMARY KEY,
    org_id     uuid NOT NULL,
    name       text NOT NULL,
    prefix     text NOT NULL,
    key_hash   text NOT NULL UNIQUE,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL,
    revoked_at timestamptz
);
CREATE INDEX api_key_org ON api_key (org_id, created_at);

-- Bitácora: quién, desde dónde, qué y con qué resultado.
CREATE TABLE audit_event (
    id     bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    org_id uuid NOT NULL,
    at     timestamptz NOT NULL,
    actor  text NOT NULL,
    email  text,
    ip     text NOT NULL,
    action text NOT NULL,
    target text NOT NULL,
    status int NOT NULL
);
CREATE INDEX audit_event_org ON audit_event (org_id, id DESC);

CREATE FUNCTION audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'audit events cannot be changed'; END $$;
CREATE TRIGGER audit_immutable BEFORE UPDATE OR DELETE ON audit_event FOR EACH ROW EXECUTE FUNCTION audit_immutable();
CREATE TRIGGER audit_no_truncate BEFORE TRUNCATE ON audit_event FOR EACH STATEMENT EXECUTE FUNCTION audit_immutable();
