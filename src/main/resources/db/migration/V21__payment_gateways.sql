-- Varias pasarelas por organización. La tabla conserva su nombre: los ids están en las direcciones de avisos ya registradas en Nuvei.
-- app_code: identificador público de la cuenta; app_key_cipher: clave secreta; extra_cipher: datos propios de cada pasarela, cifrados.
ALTER TABLE nuvei_account ADD COLUMN provider text NOT NULL DEFAULT 'nuvei';
ALTER TABLE nuvei_account ADD COLUMN extra_cipher text;
ALTER TABLE nuvei_account DROP CONSTRAINT nuvei_account_org_id_key;
ALTER TABLE nuvei_account ADD CONSTRAINT nuvei_account_org_provider UNIQUE (org_id, provider);
-- Solo una pasarela cobra a la vez.
CREATE UNIQUE INDEX nuvei_account_one_enabled ON nuvei_account (org_id) WHERE enabled;
-- Con qué cuenta se pidió cada enlace: las devoluciones van a la pasarela que cobró aunque luego se cambie.
ALTER TABLE payment_link ADD COLUMN account_id uuid REFERENCES nuvei_account;
UPDATE payment_link l SET account_id = a.id FROM nuvei_account a WHERE a.org_id = l.org_id;
