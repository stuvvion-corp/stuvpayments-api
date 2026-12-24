-- Socios: organizaciones que ofrecen el servicio a sus comercios con su propia marca.
CREATE TABLE partner_brand (
    org_id     uuid PRIMARY KEY,
    name       text NOT NULL,
    -- #RRGGBB, ya comprobado para que el texto blanco se lea encima.
    color      text NOT NULL,
    support    text NOT NULL,
    logo       bytea,
    updated_at timestamptz NOT NULL
);

-- El comercio entra con un código que le da el socio. Solo se guarda su huella.
CREATE TABLE partner_invite (
    code_hash   text PRIMARY KEY,
    partner_org uuid NOT NULL,
    label       text NOT NULL,
    created_at  timestamptz NOT NULL,
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz
);

CREATE TABLE partner_merchant (
    merchant_org uuid NOT NULL,
    partner_org  uuid NOT NULL,
    label        text NOT NULL,
    linked_at    timestamptz NOT NULL,
    ended_at     timestamptz,
    PRIMARY KEY (merchant_org, linked_at)
);
-- Un comercio tiene como máximo un socio a la vez.
CREATE UNIQUE INDEX partner_merchant_active ON partner_merchant (merchant_org) WHERE ended_at IS NULL;
CREATE INDEX partner_merchant_of ON partner_merchant (partner_org) WHERE ended_at IS NULL;
