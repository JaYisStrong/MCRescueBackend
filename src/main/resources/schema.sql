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
-- Demo data (mirrors DemoSeed.kt). Each row is guarded by its primary key.
-- =====================================================================

IF NOT EXISTS (SELECT 1 FROM dbo.users WHERE user_id = 'usr_501')
INSERT INTO dbo.users (user_id, full_name, contact_number, email, motorcycle_model, plate_number, role, device_token, created_at)
VALUES ('usr_501', 'Demo Rider', '09171234567', 'rider.demo@example.com', 'Honda Click', 'ABC 123', 'RIDER', '', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescuers WHERE rescuer_id = 'res_77')
INSERT INTO dbo.rescuers (rescuer_id, name, type, contact_number, services_offered, available, base_latitude, base_longitude, geo_location, role, device_token, created_at)
VALUES ('res_77', 'Quick Fix Shop', 'shop', '09180001111', '["Flat Tire","Battery"]', 1, 14.5991, 120.9842, geography::Point(14.5991, 120.9842, 4326), 'RESCUER', '', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescuers WHERE rescuer_id = 'res_78')
INSERT INTO dbo.rescuers (rescuer_id, name, type, contact_number, services_offered, available, base_latitude, base_longitude, geo_location, role, device_token, created_at)
VALUES ('res_78', 'Juan Mechanic', 'individual', '09180002222', '["Flat Tire","Chain / Brake"]', 1, 14.5991, 120.9842, geography::Point(14.5991, 120.9842, 4326), 'RESCUER', '', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescuers WHERE rescuer_id = 'res_79')
INSERT INTO dbo.rescuers (rescuer_id, name, type, contact_number, services_offered, available, base_latitude, base_longitude, geo_location, role, device_token, created_at)
VALUES ('res_79', 'City Tire Center', 'shop', '09180003333', '["Flat Tire","Engine Trouble"]', 1, 14.5991, 120.9842, geography::Point(14.5991, 120.9842, 4326), 'RESCUER', '', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescuers WHERE rescuer_id = 'res_80')
INSERT INTO dbo.rescuers (rescuer_id, name, type, contact_number, services_offered, available, base_latitude, base_longitude, geo_location, role, device_token, created_at)
VALUES ('res_80', 'Northside Rescue', 'shop', '09180004444', '["Accident Damage","Battery"]', 1, 14.5991, 120.9842, geography::Point(14.5991, 120.9842, 4326), 'RESCUER', '', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescue_requests WHERE request_id = 'demo-req-pending')
INSERT INTO dbo.rescue_requests (request_id, rider_id, rider_name, rider_contact, status, issue_type, description, latitude, longitude, radius_km, radius_tier, estimated_fee, fee_type, fee_amount, created_at, updated_at)
VALUES ('demo-req-pending', 'usr_501', 'Demo Rider', '09171234567', 'PENDING', 'FLAT_TIRE', 'Front tire is flat on the highway.', 14.5991, 120.9842, 3.0, 'TIER_2', 75, 'WITH_FEE', 0, 1760000000000, 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescue_requests WHERE request_id = 'demo-req-choices')
INSERT INTO dbo.rescue_requests (request_id, rider_id, rider_name, rider_contact, status, issue_type, description, latitude, longitude, radius_km, radius_tier, estimated_fee, fee_type, fee_amount, created_at, updated_at)
VALUES ('demo-req-choices', 'usr_501', 'Demo Rider', '09171234567', 'PENDING', 'BATTERY', 'Battery died in the parking area, near the mall.', 14.5991, 120.9842, 3.0, 'TIER_2', 75, 'WITH_FEE', 0, 1760000000000, 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescue_requests WHERE request_id = 'demo-req-accepted')
INSERT INTO dbo.rescue_requests (request_id, rider_id, rider_name, rider_contact, rescuer_id, status, issue_type, description, latitude, longitude, radius_km, radius_tier, estimated_fee, fee_type, fee_amount, created_at, updated_at)
VALUES ('demo-req-accepted', 'usr_501', 'Demo Rider', '09171234567', 'res_79', 'ACCEPTED', 'FLAT_TIRE', 'Front tire is flat near the mall entrance.', 14.5991, 120.9842, 1.0, 'TIER_1', 50, 'WITH_FEE', 0, 1760000000000, 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescue_requests WHERE request_id = 'demo-req-completed')
INSERT INTO dbo.rescue_requests (request_id, rider_id, rider_name, rider_contact, status, issue_type, description, latitude, longitude, radius_km, radius_tier, estimated_fee, fee_type, fee_amount, created_at, updated_at)
VALUES ('demo-req-completed', 'usr_501', 'Demo Rider', '09171234567', 'COMPLETED', 'BATTERY', 'Battery died in the parking area.', 14.5991, 120.9842, 10.0, 'TIER_4', 150, 'WITH_FEE', 0, 1760000000000, 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.rescue_requests WHERE request_id = 'demo-req-cancelled')
INSERT INTO dbo.rescue_requests (request_id, rider_id, rider_name, rider_contact, status, issue_type, description, latitude, longitude, radius_km, radius_tier, estimated_fee, fee_type, fee_amount, created_at, updated_at)
VALUES ('demo-req-cancelled', 'usr_501', 'Demo Rider', '09171234567', 'CANCELLED', 'CHAIN_BRAKE', 'Chain came off. Cancelled after fixing it myself.', 14.5991, 120.9842, 1.0, 'TIER_1', 50, 'WITH_FEE', 0, 1760000000000, 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.responses WHERE response_id = 'demo-resp-free')
INSERT INTO dbo.responses (response_id, request_id, rescuer_id, rescuer_name, rescuer_type, rescuer_contact, distance_km, fee_type, fee_amount, status, created_at)
VALUES ('demo-resp-free', 'demo-req-choices', 'res_77', 'Quick Fix Shop', 'shop', '09180001111', 0.8, 'FREE', 0, 'PENDING', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.responses WHERE response_id = 'demo-resp-fee')
INSERT INTO dbo.responses (response_id, request_id, rescuer_id, rescuer_name, rescuer_type, rescuer_contact, distance_km, fee_type, fee_amount, status, created_at)
VALUES ('demo-resp-fee', 'demo-req-choices', 'res_78', 'Juan Mechanic', 'individual', '09180002222', 1.5, 'WITH_FEE', 97.5, 'PENDING', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.responses WHERE response_id = 'demo-resp-accepted')
INSERT INTO dbo.responses (response_id, request_id, rescuer_id, rescuer_name, rescuer_type, rescuer_contact, distance_km, fee_type, fee_amount, status, created_at)
VALUES ('demo-resp-accepted', 'demo-req-accepted', 'res_79', 'City Tire Center', 'shop', '09180003333', 2.0, 'WITH_FEE', 70, 'ACCEPTED', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.messages WHERE message_id = 'demo-msg-1')
INSERT INTO dbo.messages (message_id, request_id, sender_id, sender_name, text, delivery_state, created_at)
VALUES ('demo-msg-1', 'demo-req-accepted', 'usr_501', 'Demo Rider', 'Hi, my front tire is flat on the highway.', 'SENT', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.messages WHERE message_id = 'demo-msg-2')
INSERT INTO dbo.messages (message_id, request_id, sender_id, sender_name, text, delivery_state, created_at)
VALUES ('demo-msg-2', 'demo-req-accepted', 'res_79', 'City Tire Center', 'On my way. I can be there in about 20 minutes.', 'SENT', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.messages WHERE message_id = 'demo-msg-3')
INSERT INTO dbo.messages (message_id, request_id, sender_id, sender_name, text, delivery_state, created_at)
VALUES ('demo-msg-3', 'demo-req-accepted', 'res_79', 'City Tire Center', 'Bring the spare tube, the front one is completely flat.', 'SENT', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.notifications WHERE notification_id = 'demo-notif-Quick Fix Shop')
INSERT INTO dbo.notifications (notification_id, request_id, rescuer_id, rider_id, rider_name, title, body, distance_km, estimated_fee, [read], created_at)
VALUES ('demo-notif-Quick Fix Shop', 'demo-req-pending', 'res_77', 'usr_501', 'Demo Rider', 'Rescue request nearby', 'Flat Tire - 0.8 km away. Estimated 87.', 0.8, 87, 0, 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.notifications WHERE notification_id = 'demo-notif-choices-Juan Mechanic')
INSERT INTO dbo.notifications (notification_id, request_id, rescuer_id, rider_id, rider_name, title, body, distance_km, estimated_fee, [read], created_at)
VALUES ('demo-notif-choices-Juan Mechanic', 'demo-req-choices', 'res_78', 'usr_501', 'Demo Rider', 'Rescue request nearby', 'Battery - 1.5 km away. Estimated 97.5.', 1.5, 97.5, 0, 1760000000000);

-- --------------------------------------------------------------------- done
