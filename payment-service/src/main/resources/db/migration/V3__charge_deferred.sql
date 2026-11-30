-- CHARGE_DEFERRED: the circuit breaker refused the charge before anything was sent, and a job tries it again.
ALTER TABLE payments DROP CONSTRAINT payments_status_check;
ALTER TABLE payments ADD CONSTRAINT payments_status_check
    CHECK (status IN ('CHARGING', 'CHARGE_DEFERRED', 'SUCCEEDED', 'FAILED', 'UNKNOWN', 'REFUND_PENDING', 'REFUNDED'));

DROP INDEX payments_unsettled;
CREATE INDEX payments_unsettled ON payments (updated_at) WHERE status IN ('CHARGING', 'CHARGE_DEFERRED', 'UNKNOWN', 'REFUND_PENDING');
