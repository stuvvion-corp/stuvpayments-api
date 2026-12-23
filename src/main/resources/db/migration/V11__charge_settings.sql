CREATE TABLE charge_settings (
    org_id        uuid PRIMARY KEY,
    -- Exige identificar al cliente en cada cobro nuevo. Sin fila: no.
    require_buyer boolean NOT NULL
);
