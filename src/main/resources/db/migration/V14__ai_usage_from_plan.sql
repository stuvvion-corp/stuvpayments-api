-- La IA toma su límite del plan de Management y le reporta el consumo. Las tablas de la venta propia de tokens quedan sin uso.
ALTER TABLE ai_call ADD COLUMN reported_at timestamptz;
CREATE INDEX ai_call_done ON ai_call (org_id, finished_at) WHERE status = 'DONE';
CREATE INDEX ai_call_unreported ON ai_call (finished_at) WHERE status = 'DONE' AND reported_at IS NULL;
