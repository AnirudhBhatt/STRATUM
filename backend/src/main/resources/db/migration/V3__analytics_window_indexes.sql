-- Analytics windows filter finished work by completion time. Without these indexes every bucket of
-- /analytics/throughput and every /analytics/latency call scanned the whole table (measured in Phase 10:
-- 0.3 to 0.6 s at about 83,000 transactions; see docs/performance.md).
CREATE INDEX ix_transactions_status_completed ON transactions (status, completed_at) WHERE completed_at IS NOT NULL;
CREATE INDEX ix_steps_completed ON transaction_steps (completed_at) WHERE completed_at IS NOT NULL;
CREATE INDEX ix_recovery_started ON recovery_attempts (started_at);
