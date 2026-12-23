-- IA prepagada. Cada organización compra tokens a STUVVION; la compra es un cobro normal de la organización vendedora.
CREATE TABLE ai_token_purchase (
    obligation_id uuid PRIMARY KEY REFERENCES obligation,
    org_id        uuid NOT NULL, -- quien compra
    tokens        bigint NOT NULL CHECK (tokens > 0),
    created_by    text NOT NULL,
    created_at    timestamptz NOT NULL
);

-- Cada consulta. Mientras está en RESERVED aparta tokens, para que varias a la vez no gasten más que el saldo. No se guarda el texto.
CREATE TABLE ai_call (
    id            uuid PRIMARY KEY,
    org_id        uuid NOT NULL,
    actor         text NOT NULL,
    operation     text NOT NULL,
    model         text NOT NULL,
    reserved      bigint NOT NULL CHECK (reserved > 0),
    input_tokens  bigint,
    output_tokens bigint,
    status        text NOT NULL CHECK (status IN ('RESERVED','DONE','FAILED')),
    created_at    timestamptz NOT NULL,
    finished_at   timestamptz
);
CREATE INDEX ai_call_reserved ON ai_call (org_id, created_at) WHERE status = 'RESERVED';

-- Movimientos de tokens: el saldo es la suma. source_id: cobro (compra y devolución) o consulta (uso).
CREATE TABLE ai_token_entry (
    id         uuid PRIMARY KEY,
    org_id     uuid NOT NULL,
    kind       text NOT NULL CHECK (kind IN ('PURCHASE','REFUND','USAGE')),
    source_id  uuid NOT NULL,
    delta      bigint NOT NULL CHECK (delta <> 0 AND (delta > 0) = (kind = 'PURCHASE')),
    created_at timestamptz NOT NULL,
    UNIQUE (kind, source_id)
);
CREATE INDEX ai_token_entry_org ON ai_token_entry (org_id, created_at DESC) INCLUDE (delta);

CREATE FUNCTION ai_token_entry_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'token entries cannot be changed'; END $$;
CREATE TRIGGER ai_token_entry_immutable BEFORE UPDATE OR DELETE ON ai_token_entry FOR EACH ROW EXECUTE FUNCTION ai_token_entry_immutable();

-- Búsquedas de la IA por fecha de vencimiento.
CREATE INDEX obligation_due ON obligation (org_id, due_date) WHERE status = 'PENDING';
