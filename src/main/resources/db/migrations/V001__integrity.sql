-- =====================================================================
-- V001 — Integrity migration (S6)
-- Adds foreign keys, CHECK constraints and missing indexes; archives
-- (never silently drops) orphan rows first; backfills the spatial
-- column from base coordinates. Idempotent: safe to re-run.
-- Apply to existing databases only. Fresh installs get the same
-- constraints from schema.sql. Test on a restored backup copy first.
-- =====================================================================

SET QUOTED_IDENTIFIER ON;
SET ANSI_NULLS ON;
SET ANSI_PADDING ON;
SET ANSI_WARNINGS ON;
SET CONCAT_NULL_YIELDS_NULL ON;
SET NUMERIC_ROUNDABORT OFF;
SET ARITHABORT ON;

-- ---------------------------------------------------------- archives
IF OBJECT_ID('dbo._archive_responses', 'U') IS NULL
SELECT * INTO dbo._archive_responses FROM dbo.responses WHERE 1 = 0;
IF OBJECT_ID('dbo._archive_notifications', 'U') IS NULL
SELECT * INTO dbo._archive_notifications FROM dbo.notifications WHERE 1 = 0;
IF OBJECT_ID('dbo._archive_messages', 'U') IS NULL
SELECT * INTO dbo._archive_messages FROM dbo.messages WHERE 1 = 0;
IF OBJECT_ID('dbo._archive_rescue_requests', 'U') IS NULL
SELECT * INTO dbo._archive_rescue_requests FROM dbo.rescue_requests WHERE 1 = 0;

-- Children of missing or rider-orphaned requests: archive, then delete.
INSERT INTO dbo._archive_responses
SELECT r.* FROM dbo.responses r
WHERE NOT EXISTS (SELECT 1 FROM dbo._archive_responses arc WHERE arc.response_id = r.response_id)
  AND (NOT EXISTS (SELECT 1 FROM dbo.rescue_requests q WHERE q.request_id = r.request_id)
   OR EXISTS (SELECT 1 FROM dbo.rescue_requests q
              LEFT JOIN dbo.auth_users a ON q.rider_id = a.user_id
              WHERE q.request_id = r.request_id AND a.user_id IS NULL));
DELETE FROM dbo.responses
WHERE NOT EXISTS (SELECT 1 FROM dbo.rescue_requests q WHERE q.request_id = responses.request_id)
   OR EXISTS (SELECT 1 FROM dbo.rescue_requests q
              LEFT JOIN dbo.auth_users a ON q.rider_id = a.user_id
              WHERE q.request_id = responses.request_id AND a.user_id IS NULL);

INSERT INTO dbo._archive_notifications
SELECT n.* FROM dbo.notifications n
WHERE NOT EXISTS (SELECT 1 FROM dbo._archive_notifications arc WHERE arc.notification_id = n.notification_id)
  AND (NOT EXISTS (SELECT 1 FROM dbo.rescue_requests q WHERE q.request_id = n.request_id)
   OR EXISTS (SELECT 1 FROM dbo.rescue_requests q
              LEFT JOIN dbo.auth_users a ON q.rider_id = a.user_id
              WHERE q.request_id = n.request_id AND a.user_id IS NULL));
DELETE FROM dbo.notifications
WHERE NOT EXISTS (SELECT 1 FROM dbo.rescue_requests q WHERE q.request_id = notifications.request_id)
   OR EXISTS (SELECT 1 FROM dbo.rescue_requests q
              LEFT JOIN dbo.auth_users a ON q.rider_id = a.user_id
              WHERE q.request_id = notifications.request_id AND a.user_id IS NULL);

INSERT INTO dbo._archive_messages
SELECT m.* FROM dbo.messages m
WHERE NOT EXISTS (SELECT 1 FROM dbo._archive_messages arc WHERE arc.message_id = m.message_id)
  AND (NOT EXISTS (SELECT 1 FROM dbo.rescue_requests q WHERE q.request_id = m.request_id)
   OR EXISTS (SELECT 1 FROM dbo.rescue_requests q
              LEFT JOIN dbo.auth_users a ON q.rider_id = a.user_id
              WHERE q.request_id = m.request_id AND a.user_id IS NULL));
DELETE FROM dbo.messages
WHERE NOT EXISTS (SELECT 1 FROM dbo.rescue_requests q WHERE q.request_id = messages.request_id)
   OR EXISTS (SELECT 1 FROM dbo.rescue_requests q
              LEFT JOIN dbo.auth_users a ON q.rider_id = a.user_id
              WHERE q.request_id = messages.request_id AND a.user_id IS NULL);

-- Requests whose rider has no auth account: archive, then delete.
INSERT INTO dbo._archive_rescue_requests
SELECT q.* FROM dbo.rescue_requests q
LEFT JOIN dbo.auth_users a ON q.rider_id = a.user_id
WHERE a.user_id IS NULL AND NOT EXISTS (
    SELECT 1 FROM dbo._archive_rescue_requests arc WHERE arc.request_id = q.request_id);
DELETE FROM dbo.rescue_requests
WHERE rider_id NOT IN (SELECT user_id FROM dbo.auth_users);

-- Empty-string assigned rescuer -> NULL so the FK below can be created.
UPDATE dbo.rescue_requests SET rescuer_id = NULL WHERE rescuer_id = '';

-- --------------------------------------------------- spatial backfill
-- geography::Point(latitude, longitude, 4326) — SQL Server order is lat FIRST.
UPDATE dbo.rescuers
SET geo_location = geography::Point(base_latitude, base_longitude, 4326)
WHERE geo_location IS NULL
  AND base_latitude BETWEEN -90 AND 90
  AND base_longitude BETWEEN -180 AND 180
  AND NOT (base_latitude = 0 AND base_longitude = 0);

-- ------------------------------------------------------- foreign keys
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_rescue_requests_rider')
ALTER TABLE dbo.rescue_requests ADD CONSTRAINT FK_rescue_requests_rider FOREIGN KEY (rider_id) REFERENCES dbo.auth_users(user_id);
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_requests_assigned_rescuer')
ALTER TABLE dbo.rescue_requests ADD CONSTRAINT FK_requests_assigned_rescuer FOREIGN KEY (rescuer_id) REFERENCES dbo.rescuers(rescuer_id);
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_responses_request')
ALTER TABLE dbo.responses ADD CONSTRAINT FK_responses_request FOREIGN KEY (request_id) REFERENCES dbo.rescue_requests(request_id) ON DELETE CASCADE;
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_responses_rescuer')
ALTER TABLE dbo.responses ADD CONSTRAINT FK_responses_rescuer FOREIGN KEY (rescuer_id) REFERENCES dbo.rescuers(rescuer_id);
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_messages_request')
ALTER TABLE dbo.messages ADD CONSTRAINT FK_messages_request FOREIGN KEY (request_id) REFERENCES dbo.rescue_requests(request_id) ON DELETE CASCADE;
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_notifications_request')
ALTER TABLE dbo.notifications ADD CONSTRAINT FK_notifications_request FOREIGN KEY (request_id) REFERENCES dbo.rescue_requests(request_id) ON DELETE CASCADE;
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_notifications_rescuer')
ALTER TABLE dbo.notifications ADD CONSTRAINT FK_notifications_rescuer FOREIGN KEY (rescuer_id) REFERENCES dbo.rescuers(rescuer_id);
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_notifications_rider')
ALTER TABLE dbo.notifications ADD CONSTRAINT FK_notifications_rider FOREIGN KEY (rider_id) REFERENCES dbo.auth_users(user_id);
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_auth_tokens_user')
ALTER TABLE dbo.auth_tokens ADD CONSTRAINT FK_auth_tokens_user FOREIGN KEY (user_id) REFERENCES dbo.auth_users(user_id) ON DELETE CASCADE;
IF NOT EXISTS (SELECT 1 FROM sys.foreign_keys WHERE name = 'FK_push_tokens_user')
ALTER TABLE dbo.push_tokens ADD CONSTRAINT FK_push_tokens_user FOREIGN KEY (user_id) REFERENCES dbo.auth_users(user_id) ON DELETE CASCADE;

-- ---------------------------------------------------------- CHECKs
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_rescue_requests_status')
ALTER TABLE dbo.rescue_requests ADD CONSTRAINT CK_rescue_requests_status CHECK (status IN ('PENDING','ACCEPTED','EN_ROUTE','COMPLETED','CANCELLED','EXPIRED'));
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_responses_status')
ALTER TABLE dbo.responses ADD CONSTRAINT CK_responses_status CHECK (status IN ('PENDING','ACCEPTED','REJECTED','TAKEN'));
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_rescue_requests_fee')
ALTER TABLE dbo.rescue_requests ADD CONSTRAINT CK_rescue_requests_fee CHECK (estimated_fee >= 0 AND (fee_amount IS NULL OR fee_amount >= 0));
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_responses_fee')
ALTER TABLE dbo.responses ADD CONSTRAINT CK_responses_fee CHECK (fee_amount >= 0 AND distance_km >= 0);
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_rescue_requests_coords')
ALTER TABLE dbo.rescue_requests ADD CONSTRAINT CK_rescue_requests_coords CHECK (latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180);
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_rescuers_coords')
ALTER TABLE dbo.rescuers ADD CONSTRAINT CK_rescuers_coords CHECK (base_latitude BETWEEN -90 AND 90 AND base_longitude BETWEEN -180 AND 180);

-- ---------------------------------------------------------- indexes
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_messages_request_created' AND object_id = OBJECT_ID('dbo.messages'))
CREATE INDEX IX_messages_request_created ON dbo.messages (request_id, created_at);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_rescue_requests_status_created' AND object_id = OBJECT_ID('dbo.rescue_requests'))
CREATE INDEX IX_rescue_requests_status_created ON dbo.rescue_requests (status, created_at);

SELECT 'V001 applied' AS result,
       (SELECT COUNT(*) FROM sys.foreign_keys) AS fk_count,
       (SELECT COUNT(*) FROM sys.check_constraints) AS check_count;
