-- =====================================================================
-- MCRescueApp - Microsoft SQL Server 2025 database script (idempotent)
--
-- Safe to re-run: every CREATE TABLE / CREATE INDEX / demo INSERT is
-- guarded by an existence check. Restarting the backend with
-- MCRESCUE_SQL_INIT=always therefore never wipes live sessions and never
-- fails on duplicate demo keys.
--
-- Spatial upgrade (SRID 4326):
--   rescuers.geo_location GEOGRAPHY  + SIX_rescuers_geo SPATIAL INDEX
-- so proximity matching uses STDistance() against an R-tree index instead
-- of a table scan over lat/lng floats.
--
-- Runs on: Microsoft SQL Server 2025
--          (docker image mcr.microsoft.com/mssql/server:2025-latest)
-- =====================================================================

-- Spatial indexes demand these session options. JDBC usually defaults them
-- correctly, but sqlcmd/SSMS do not, so pin them for every client.
SET ANSI_NULLS ON;
SET QUOTED_IDENTIFIER ON;
SET ANSI_PADDING ON;
SET ANSI_WARNINGS ON;
SET ARITHABORT ON;
SET CONCAT_NULL_YIELDS_NULL ON;
SET NUMERIC_ROUNDABORT OFF;

-- ---------------------------------------------------------------- core tables

IF OBJECT_ID('dbo.users', 'U') IS NULL
CREATE TABLE dbo.users (
    user_id          NVARCHAR(50) PRIMARY KEY,
    full_name        NVARCHAR(120) NOT NULL,
    contact_number   NVARCHAR(30) NOT NULL,
    email            NVARCHAR(120) NOT NULL UNIQUE,
    motorcycle_model NVARCHAR(60) NULL,
    plate_number     NVARCHAR(15) NULL,
    role             NVARCHAR(20) NOT NULL,  -- RIDER | RESCUER
    device_token     NVARCHAR(255) NULL,
    created_at       BIGINT NOT NULL
);

IF OBJECT_ID('dbo.rescuers', 'U') IS NULL
CREATE TABLE dbo.rescuers (
    rescuer_id       NVARCHAR(50) PRIMARY KEY,
    name             NVARCHAR(120) NOT NULL,
    type             NVARCHAR(20) NOT NULL,  -- 'shop' | 'individual'
    contact_number   NVARCHAR(30) NOT NULL,
    services_offered NVARCHAR(MAX) NOT NULL DEFAULT '[]',
    available        BIT NOT NULL DEFAULT 0,
    base_latitude    FLOAT NOT NULL DEFAULT 0,
    base_longitude   FLOAT NOT NULL DEFAULT 0,
    geo_location     GEOGRAPHY NULL,          -- SRID 4326, backfilled below
    role             NVARCHAR(20) NOT NULL,   -- RESCUER
    device_token     NVARCHAR(255) NULL,
    created_at       BIGINT NOT NULL
);

IF OBJECT_ID('dbo.rescue_requests', 'U') IS NULL
CREATE TABLE dbo.rescue_requests (
    request_id     NVARCHAR(50) PRIMARY KEY,
    rider_id       NVARCHAR(50) NOT NULL,
    rider_name     NVARCHAR(120) NOT NULL,
    rider_contact  NVARCHAR(30) NOT NULL,
    rescuer_id     NVARCHAR(50) NULL,
    status         NVARCHAR(20) NOT NULL DEFAULT 'PENDING',
    issue_type     NVARCHAR(60) NOT NULL,
    description    NVARCHAR(MAX) NOT NULL,
    latitude       FLOAT NOT NULL DEFAULT 0,
    longitude      FLOAT NOT NULL DEFAULT 0,
    radius_km      FLOAT NOT NULL DEFAULT 1,
    radius_tier    NVARCHAR(20) NOT NULL DEFAULT 'TIER_1',
    estimated_fee  FLOAT NOT NULL DEFAULT 0,
    fee_type       NVARCHAR(20) NOT NULL DEFAULT 'WITH_FEE',
    fee_amount     FLOAT NOT NULL DEFAULT 0,
    created_at     BIGINT NOT NULL,
    updated_at     BIGINT NOT NULL
);

-- Rider contact / address fields exposed in every live request payload.
-- Guarded ALTERs keep this script safe to re-run on an existing database.
IF COL_LENGTH('dbo.rescue_requests', 'rider_phone') IS NULL
    ALTER TABLE dbo.rescue_requests ADD rider_phone NVARCHAR(30) NULL;
IF COL_LENGTH('dbo.rescue_requests', 'address_label') IS NULL
    ALTER TABLE dbo.rescue_requests ADD address_label NVARCHAR(255) NULL;
-- Matched rescuer details + live coordinates, so the rider's REST poll of the
-- request receives smooth position updates even when the WebSocket drops.
IF COL_LENGTH('dbo.rescue_requests', 'rescuer_name') IS NULL
    ALTER TABLE dbo.rescue_requests ADD rescuer_name NVARCHAR(120) NULL;
IF COL_LENGTH('dbo.rescue_requests', 'rescuer_phone') IS NULL
    ALTER TABLE dbo.rescue_requests ADD rescuer_phone NVARCHAR(30) NULL;
IF COL_LENGTH('dbo.rescue_requests', 'rescuer_latitude') IS NULL
    ALTER TABLE dbo.rescue_requests ADD rescuer_latitude FLOAT NULL;
IF COL_LENGTH('dbo.rescue_requests', 'rescuer_longitude') IS NULL
    ALTER TABLE dbo.rescue_requests ADD rescuer_longitude FLOAT NULL;

IF OBJECT_ID('dbo.responses', 'U') IS NULL
CREATE TABLE dbo.responses (
    response_id     NVARCHAR(50) PRIMARY KEY,
    request_id      NVARCHAR(50) NOT NULL,
    rescuer_id      NVARCHAR(50) NOT NULL,
    rescuer_name    NVARCHAR(120) NOT NULL,
    rescuer_type    NVARCHAR(20) NOT NULL,
    rescuer_contact NVARCHAR(30) NOT NULL,
    distance_km     FLOAT NOT NULL DEFAULT 0,
    fee_type        NVARCHAR(20) NOT NULL DEFAULT 'WITH_FEE',
    fee_amount      FLOAT NOT NULL DEFAULT 0,
    status          NVARCHAR(20) NOT NULL DEFAULT 'PENDING',
    created_at      BIGINT NOT NULL
);

IF OBJECT_ID('dbo.messages', 'U') IS NULL
CREATE TABLE dbo.messages (
    message_id     NVARCHAR(50) PRIMARY KEY,
    request_id     NVARCHAR(50) NOT NULL,
    sender_id      NVARCHAR(50) NOT NULL,
    sender_name    NVARCHAR(120) NOT NULL,
    text           NVARCHAR(MAX) NOT NULL,
    delivery_state NVARCHAR(20) NOT NULL DEFAULT 'SENT',
    created_at     BIGINT NOT NULL
);

IF OBJECT_ID('dbo.notifications', 'U') IS NULL
CREATE TABLE dbo.notifications (
    notification_id NVARCHAR(50) PRIMARY KEY,
    request_id      NVARCHAR(50) NOT NULL,
    rescuer_id      NVARCHAR(50) NOT NULL,
    rider_id        NVARCHAR(50) NOT NULL,
    rider_name      NVARCHAR(120) NOT NULL,
    title           NVARCHAR(120) NOT NULL,
    body            NVARCHAR(255) NOT NULL,
    distance_km     FLOAT NOT NULL DEFAULT 0,
    estimated_fee   FLOAT NOT NULL DEFAULT 0,
    [read]          BIT NOT NULL DEFAULT 0,
    created_at      BIGINT NOT NULL
);

-- ----------------------------------------------------------- auth / push tables

IF OBJECT_ID('dbo.auth_users', 'U') IS NULL
CREATE TABLE dbo.auth_users (
    user_id       NVARCHAR(50) PRIMARY KEY,
    auth_provider NVARCHAR(20) NOT NULL,   -- LOCAL
    auth_id       NVARCHAR(255) NOT NULL,  -- login identifier (email)
    password_hash NVARCHAR(255) NOT NULL,
    email         NVARCHAR(120) NOT NULL,
    role          NVARCHAR(20) NOT NULL,   -- RIDER | RESCUER
    created_at    BIGINT NOT NULL
);

IF OBJECT_ID('dbo.auth_tokens', 'U') IS NULL
CREATE TABLE dbo.auth_tokens (
    token      NVARCHAR(255) PRIMARY KEY,
    user_id    NVARCHAR(50) NOT NULL,
    created_at BIGINT NOT NULL
);

IF OBJECT_ID('dbo.push_tokens', 'U') IS NULL
CREATE TABLE dbo.push_tokens (
    token_id   NVARCHAR(255) PRIMARY KEY,
    user_id    NVARCHAR(50) NOT NULL,
    platform   NVARCHAR(20) NOT NULL,   -- ANDROID | IOS
    created_at BIGINT NOT NULL
);

-- --------------------------------------------------- additive migrations (v1 -> v2)

-- Spatial column for databases created before the live-tracking upgrade.
IF COL_LENGTH('dbo.rescuers', 'geo_location') IS NULL
ALTER TABLE dbo.rescuers ADD geo_location GEOGRAPHY NULL;

-- Accepted rescuer on the request (used by the tracking screen).
IF COL_LENGTH('dbo.rescue_requests', 'rescuer_id') IS NULL
ALTER TABLE dbo.rescue_requests ADD rescuer_id NVARCHAR(50) NULL;

-- Backfill geography from the legacy float columns. Runs on every boot but
-- only touches rows that have no point yet, so it is effectively a no-op.
UPDATE dbo.rescuers
SET geo_location = geography::Point(base_latitude, base_longitude, 4326)
WHERE geo_location IS NULL
  AND base_latitude <> 0
  AND base_longitude <> 0;

-- ---------------------------------------------------------------- indexes

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_rescue_requests_rider_status' AND object_id = OBJECT_ID('dbo.rescue_requests'))
CREATE INDEX IX_rescue_requests_rider_status ON dbo.rescue_requests (rider_id, status);

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_responses_request_status' AND object_id = OBJECT_ID('dbo.responses'))
CREATE INDEX IX_responses_request_status ON dbo.responses (request_id, status);

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_notifications_request_rescuer' AND object_id = OBJECT_ID('dbo.notifications'))
CREATE INDEX IX_notifications_request_rescuer ON dbo.notifications (request_id, rescuer_id);

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_auth_users_email' AND object_id = OBJECT_ID('dbo.auth_users'))
CREATE INDEX IX_auth_users_email ON dbo.auth_users (email);

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_auth_tokens_user' AND object_id = OBJECT_ID('dbo.auth_tokens'))
CREATE INDEX IX_auth_tokens_user ON dbo.auth_tokens (user_id);

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_push_tokens_user' AND object_id = OBJECT_ID('dbo.push_tokens'))
CREATE INDEX IX_push_tokens_user ON dbo.push_tokens (user_id);

-- Native spatial index: sub-millisecond proximity lookups via STDistance.
-- GEOGRAPHY_AUTO_GRID picks an adaptive grid; SQL Server 2025 rejects an
-- explicit BOUNDING_BOX for geography columns, so none is supplied.
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'SIX_rescuers_geo' AND object_id = OBJECT_ID('dbo.rescuers'))
CREATE SPATIAL INDEX SIX_rescuers_geo ON dbo.rescuers(geo_location) USING GEOGRAPHY_AUTO_GRID;

-- =====================================================================

-- --------------------------------------------------- integrity (S6, fresh installs)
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
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_messages_request_created' AND object_id = OBJECT_ID('dbo.messages'))
CREATE INDEX IX_messages_request_created ON dbo.messages (request_id, created_at);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_rescue_requests_status_created' AND object_id = OBJECT_ID('dbo.rescue_requests'))
CREATE INDEX IX_rescue_requests_status_created ON dbo.rescue_requests (status, created_at);


-- Demo data lives in seed_demo.sql (run after this file).
