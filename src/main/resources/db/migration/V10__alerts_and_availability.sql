-- Actividad poco común de una persona o conexión en un día de Ecuador. Sale de la bitácora.
CREATE TABLE activity_alert (
    id             uuid PRIMARY KEY,
    org_id         uuid NOT NULL,
    kind           text NOT NULL,
    actor          text NOT NULL,
    email          text,
    day            date NOT NULL,
    count          bigint NOT NULL,
    created_at     timestamptz NOT NULL,
    notified_at    timestamptz,
    reviewed_at    timestamptz,
    reviewed_by    text,
    -- Cuánto había al revisarla: si llega al doble, se vuelve a abrir.
    reviewed_count bigint,
    note           text,
    -- Veces que se ha vuelto a abrir. Distingue el correo de cada una.
    reopened       int NOT NULL DEFAULT 0,
    UNIQUE (org_id, kind, actor, day)
);
CREATE INDEX activity_alert_org ON activity_alert (org_id, created_at DESC);
CREATE INDEX activity_alert_unsent ON activity_alert (created_at) WHERE notified_at IS NULL;
CREATE INDEX audit_event_at ON audit_event (at);

CREATE TABLE alert_settings (
    org_id uuid PRIMARY KEY,
    -- Vacío: las alertas se ven solo en la aplicación.
    email  text NOT NULL
);

-- Tramos en que el servicio estuvo funcionando con su base. El hueco entre dos tramos es una interrupción.
CREATE TABLE uptime_period (
    id         uuid PRIMARY KEY,
    started_at timestamptz NOT NULL,
    last_seen  timestamptz NOT NULL
);
CREATE INDEX uptime_period_seen ON uptime_period (last_seen);
