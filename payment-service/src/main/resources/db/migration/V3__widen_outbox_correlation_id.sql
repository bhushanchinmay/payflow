-- The Idempotency-Key becomes the correlation ID, and the API accepts keys up to 200 characters.
ALTER TABLE outbox_events ALTER COLUMN correlation_id TYPE VARCHAR(200);
