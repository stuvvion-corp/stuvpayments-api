-- Recordatorios automáticos por correo. Una regla por organización.
CREATE TABLE reminder_rule (
    org_id     uuid PRIMARY KEY,
    enabled    boolean NOT NULL,
    -- Días respecto al vencimiento, separados por coma: -3 es tres días antes, 0 el mismo día, 7 una semana después.
    days       text NOT NULL,
    reply_to   text NOT NULL,
    subject    text NOT NULL,
    body       text NOT NULL,
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL
);

-- Cada correo. Se anota antes de enviarlo: así un reinicio no lo manda dos veces. offset_day NULL: lo envió una persona.
CREATE TABLE reminder (
    id            uuid PRIMARY KEY,
    org_id        uuid NOT NULL,
    obligation_id uuid NOT NULL REFERENCES obligation,
    offset_day    int,
    -- Vencimiento y destinatario del momento.
    due_date      date,
    recipient     text NOT NULL,
    sent_by       text NOT NULL,
    status        text NOT NULL CHECK (status IN ('SENDING','SENT','FAILED')),
    attempts      int NOT NULL,
    created_at    timestamptz NOT NULL,
    updated_at    timestamptz NOT NULL,
    UNIQUE (obligation_id, offset_day)
);
CREATE INDEX reminder_obligation ON reminder (org_id, obligation_id, created_at);
