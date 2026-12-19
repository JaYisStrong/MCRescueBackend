-- Seed demo data (split from schema.sql in S6). Run after schema.sql.
-- Demo rider login: rider.demo@example.com / DemoPass123 (BCrypt hash below).

SET QUOTED_IDENTIFIER ON;
SET ANSI_NULLS ON;
SET ANSI_PADDING ON;
SET ANSI_WARNINGS ON;
SET CONCAT_NULL_YIELDS_NULL ON;
SET NUMERIC_ROUNDABORT OFF;
SET ARITHABORT ON;

-- Demo data (mirrors DemoSeed.kt). Each row is guarded by its primary key.
-- =====================================================================

IF NOT EXISTS (SELECT 1 FROM dbo.auth_users WHERE user_id = 'usr_501')
INSERT INTO dbo.auth_users (user_id, auth_provider, auth_id, password_hash, email, role, created_at)
VALUES ('usr_501', 'LOCAL', 'rider.demo@example.com', '$2a$10$0uAU9BvnSEWI/zwb2HtOpOd8h9fLFl.EVUYq0QoH5NqMGKySBu/vq', 'rider.demo@example.com', 'RIDER', 1760000000000);

IF NOT EXISTS (SELECT 1 FROM dbo.users WHERE user_id = 'usr_501' OR email = 'rider.demo@example.com')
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
