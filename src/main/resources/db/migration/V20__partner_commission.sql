-- Comisión que el socio acordó con el comercio, en centésimas de punto (150 = 1,50 %). Solo se calcula: no se cobra ni se descuenta.
ALTER TABLE partner_merchant ADD COLUMN commission_bps int NOT NULL DEFAULT 0 CHECK (commission_bps BETWEEN 0 AND 5000);
