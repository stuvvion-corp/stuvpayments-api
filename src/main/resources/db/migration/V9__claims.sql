-- Reclamos de quien paga. Plazo de respuesta y numeración por organización.
CREATE TABLE claim_settings (
    org_id        uuid PRIMARY KEY,
    response_days int NOT NULL CHECK (response_days BETWEEN 1 AND 30),
    last_number   bigint NOT NULL
);

CREATE TABLE claim (
    id            uuid PRIMARY KEY,
    org_id        uuid NOT NULL,
    number        bigint NOT NULL,
    obligation_id uuid NOT NULL REFERENCES obligation,
    kind          text NOT NULL CHECK (kind IN ('NOT_RECOGNIZED','DUPLICATE','WRONG_AMOUNT','NOT_REFLECTED','REFUND','OTHER')),
    claimant      text NOT NULL,
    -- Correo o teléfono para responder.
    contact       text NOT NULL,
    -- Qué pasó, cuándo y qué pide: lo que exige el libro de reclamos.
    description   text NOT NULL,
    happened_on   date NOT NULL,
    request       text NOT NULL,
    -- NULL: lo presentó la persona desde la página de pago.
    created_by    text,
    created_at    timestamptz NOT NULL,
    -- Último día para responder. No cambia aunque se cambie el plazo.
    due_on        date NOT NULL,
    answer        text,
    answered_by   text,
    answered_at   timestamptz,
    UNIQUE (org_id, number)
);
CREATE INDEX claim_open ON claim (org_id, due_on) WHERE answered_at IS NULL;
CREATE INDEX claim_answered ON claim (org_id, answered_at DESC) WHERE answered_at IS NOT NULL;
CREATE INDEX claim_created ON claim (org_id, created_at);
CREATE INDEX claim_obligation ON claim (obligation_id);
