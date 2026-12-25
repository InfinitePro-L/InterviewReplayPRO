-- V3: Add logical MQ dispatch generation column to analysis_job for DLQ & async callback fencing
-- Idempotent column existence check to safely recover from partial DDL failures

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'analysis_job'
      AND COLUMN_NAME = 'dispatch_generation'
);
SET @ddl := IF(
    @has_col = 0,
    'ALTER TABLE analysis_job ADD COLUMN dispatch_generation INT NOT NULL DEFAULT 1 COMMENT ''MQ 投递代次，初始为 1，仅在租约回收重投或遗留 DLQ 恢复时原子递增'' AFTER recovery_count',
    'SELECT 1'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
