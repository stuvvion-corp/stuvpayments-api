-- Callback idempotente de Flyway (se ejecuta tras cada migrate con el rol migrador, propietario del esquema).
-- El init de PostgreSQL crea stuvpayments_app solo con CONNECT: los permisos sobre tablas se conceden aquí.
-- Sin DELETE ni TRUNCATE. Si el rol no existe (dev, Testcontainers) no hace nada.
DO $grants$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'stuvpayments_app') THEN
        GRANT USAGE ON SCHEMA public TO stuvpayments_app;
        GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA public TO stuvpayments_app;
        REVOKE DELETE, TRUNCATE ON ALL TABLES IN SCHEMA public FROM stuvpayments_app;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO stuvpayments_app;
    END IF;
END
$grants$;
