CREATE TABLE reconciliation_run_breaks (
    run_id UUID NOT NULL REFERENCES reconciliation_runs(id),
    break_id UUID NOT NULL REFERENCES reconciliation_breaks(id),
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (run_id, break_id)
);

INSERT INTO reconciliation_run_breaks(run_id, break_id, created_at)
SELECT run_id, id, created_at FROM reconciliation_breaks;

CREATE OR REPLACE FUNCTION payflow_reject_history_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% rows are immutable', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER ledger_entries_immutable
BEFORE UPDATE OR DELETE ON ledger_entries
FOR EACH ROW EXECUTE FUNCTION payflow_reject_history_change();
CREATE TRIGGER journal_transactions_immutable
BEFORE UPDATE OR DELETE ON journal_transactions
FOR EACH ROW EXECUTE FUNCTION payflow_reject_history_change();
CREATE TRIGGER audit_records_immutable
BEFORE UPDATE OR DELETE ON audit_records
FOR EACH ROW EXECUTE FUNCTION payflow_reject_history_change();
CREATE TRIGGER break_resolutions_immutable
BEFORE UPDATE OR DELETE ON break_resolutions
FOR EACH ROW EXECUTE FUNCTION payflow_reject_history_change();
