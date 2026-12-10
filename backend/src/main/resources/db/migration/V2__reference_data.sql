-- Reference data: roles, permissions, logical services and a synthetic demonstration catalogue.
-- Everything below is SYNTHETIC. No real customers, products or payment instruments.

INSERT INTO roles (code, name, description) VALUES
    ('ADMINISTRATOR',       'Administrator',        'Full access including user management'),
    ('OPERATIONS_ENGINEER', 'Operations Engineer',  'Runs and recovers transactions, manages alerts and fault profiles'),
    ('ANALYST',             'Analyst',              'Reads transactions, events, analytics and audit trail'),
    ('VIEWER',              'Read-only Viewer',     'Reads transactions, services, alerts and the analytics overview');

INSERT INTO permissions (code, description) VALUES
    ('TRANSACTION_READ',    'View transactions, steps and timelines'),
    ('TRANSACTION_CREATE',  'Start new transactions'),
    ('TRANSACTION_RECOVER', 'Retry and recover transactions'),
    ('SIMULATION_SCENARIO', 'Start transactions with a fault scenario'),
    ('EVENT_READ',          'View event stream and dead letters'),
    ('EVENT_REPLAY',        'Replay or discard dead-lettered events'),
    ('SERVICE_READ',        'View services, health and topology'),
    ('SERVICE_CONFIGURE',   'Change fault profiles and retry policies'),
    ('ALERT_READ',          'View alerts'),
    ('ALERT_MANAGE',        'Change alert status'),
    ('ANALYTICS_READ',      'View analytics'),
    ('AUDIT_READ',          'View the audit trail'),
    ('USER_MANAGE',         'Manage users and role assignments');

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r JOIN permissions p ON
    r.code = 'ADMINISTRATOR'
 OR (r.code = 'OPERATIONS_ENGINEER' AND p.code IN (
        'TRANSACTION_READ', 'TRANSACTION_CREATE', 'TRANSACTION_RECOVER', 'SIMULATION_SCENARIO',
        'EVENT_READ', 'EVENT_REPLAY', 'SERVICE_READ', 'SERVICE_CONFIGURE',
        'ALERT_READ', 'ALERT_MANAGE', 'ANALYTICS_READ'))
 OR (r.code = 'ANALYST' AND p.code IN (
        'TRANSACTION_READ', 'EVENT_READ', 'SERVICE_READ', 'ALERT_READ', 'ANALYTICS_READ', 'AUDIT_READ'))
 OR (r.code = 'VIEWER' AND p.code IN (
        'TRANSACTION_READ', 'SERVICE_READ', 'ALERT_READ', 'ANALYTICS_READ'));

-- Logical services. "simulated" marks in-process adapters whose behaviour is shaped by fault profiles.
INSERT INTO service_registry (code, name, description, simulated, layout) VALUES
    ('ORCHESTRATOR', 'Orchestration Engine', 'Runs Sagas and owns transaction state',             FALSE, '{"x": 0,  "y": 0.6, "z": 0}'),
    ('CUSTOMER',     'Customer Service',     'Validates customer status and credit (simulated)',  TRUE,  '{"x": -3, "y": 0, "z": 1.6}'),
    ('ORDER',        'Order Service',        'Creates and cancels orders (simulated)',            TRUE,  '{"x": -1, "y": 0, "z": 2.2}'),
    ('PAYMENT',      'Payment Service',      'Authorizes and voids payments (simulated)',         TRUE,  '{"x": 1,  "y": 0, "z": 2.2}'),
    ('INVENTORY',    'Inventory Service',    'Reserves and releases stock (simulated)',           TRUE,  '{"x": 3,  "y": 0, "z": 1.6}'),
    ('NOTIFICATION', 'Notification Service', 'Records customer notifications from events',        FALSE, '{"x": -1.6, "y": 0, "z": -2.4}'),
    ('ANALYTICS',    'Analytics Service',    'Aggregates outcome rollups from events',            FALSE, '{"x": 1.6,  "y": 0, "z": -2.4}');

INSERT INTO service_dependencies (service_id, depends_on_id, interaction)
SELECT s.id, d.id, x.interaction
FROM (VALUES
    ('ORCHESTRATOR', 'CUSTOMER',     'SYNC'),
    ('ORCHESTRATOR', 'ORDER',        'SYNC'),
    ('ORCHESTRATOR', 'PAYMENT',      'SYNC'),
    ('ORCHESTRATOR', 'INVENTORY',    'SYNC'),
    ('NOTIFICATION', 'ORCHESTRATOR', 'ASYNC'),
    ('ANALYTICS',    'ORCHESTRATOR', 'ASYNC')
) AS x (service_code, depends_on_code, interaction)
JOIN service_registry s ON s.code = x.service_code
JOIN service_registry d ON d.code = x.depends_on_code;

INSERT INTO retry_policies (service_code, max_attempts, initial_backoff_ms, backoff_multiplier, max_backoff_ms, timeout_ms) VALUES
    ('CUSTOMER',     3, 200, 2.0, 2000, 1500),
    ('ORDER',        3, 200, 2.0, 2000, 1500),
    ('PAYMENT',      3, 300, 2.0, 3000, 2500),
    ('INVENTORY',    3, 200, 2.0, 2000, 1500),
    ('NOTIFICATION', 5, 500, 2.0, 8000, 2000);

-- Synthetic customers. CUS-10007 is suspended and CUS-10008 has a low credit limit, for validation scenarios.
INSERT INTO customers (id, external_ref, name, email, status, credit_limit) VALUES
    (gen_random_uuid(), 'CUS-10001', 'Northwind Studio',      'ops@northwind.example',      'ACTIVE',    25000.00),
    (gen_random_uuid(), 'CUS-10002', 'Halcyon Labs',          'billing@halcyon.example',    'ACTIVE',    50000.00),
    (gen_random_uuid(), 'CUS-10003', 'Meridian Outfitters',   'orders@meridian.example',    'ACTIVE',    12000.00),
    (gen_random_uuid(), 'CUS-10004', 'Juniper & Pine',        'hello@juniperpine.example',  'ACTIVE',     8000.00),
    (gen_random_uuid(), 'CUS-10005', 'Atlas Field Services',  'finance@atlasfs.example',    'ACTIVE',    40000.00),
    (gen_random_uuid(), 'CUS-10006', 'Lumen Architecture',    'studio@lumen.example',       'ACTIVE',    15000.00),
    (gen_random_uuid(), 'CUS-10007', 'Driftwood Supply Co.',  'accounts@driftwood.example', 'SUSPENDED', 10000.00),
    (gen_random_uuid(), 'CUS-10008', 'Quill Paper Goods',     'team@quill.example',         'ACTIVE',      150.00),
    (gen_random_uuid(), 'CUS-10009', 'Solstice Health',       'procure@solstice.example',   'ACTIVE',    60000.00),
    (gen_random_uuid(), 'CUS-10010', 'Basalt Robotics',       'ops@basalt.example',         'ACTIVE',    30000.00);

INSERT INTO products (id, sku, name, unit_price, digital) VALUES
    (gen_random_uuid(), 'STR-AUD-01', 'Studio Monitor Headphones', 249.00, FALSE),
    (gen_random_uuid(), 'STR-KBD-02', 'Low-profile Keyboard',      129.00, FALSE),
    (gen_random_uuid(), 'STR-DSP-03', '27" Reference Display',     899.00, FALSE),
    (gen_random_uuid(), 'STR-DCK-04', 'Thunderbolt Dock',          219.00, FALSE),
    (gen_random_uuid(), 'STR-CAM-05', '4K Conference Camera',      449.00, FALSE),
    (gen_random_uuid(), 'STR-CHR-06', 'Task Chair',                639.00, FALSE),
    (gen_random_uuid(), 'STR-LMP-07', 'Desk Lamp',                  89.00, FALSE),
    (gen_random_uuid(), 'STR-LTD-08', 'Limited Edition Print',     180.00, FALSE),
    (gen_random_uuid(), 'STR-SUB-01', 'Design Suite, annual',      299.00, TRUE),
    (gen_random_uuid(), 'STR-SUB-02', 'Analytics Seat, annual',    159.00, TRUE);

-- STR-LTD-08 starts with very little stock so INVENTORY_FAILURE can happen naturally, not only by scenario.
INSERT INTO inventory_items (product_id, on_hand)
SELECT id, CASE sku WHEN 'STR-LTD-08' THEN 3 ELSE 500 END
FROM products WHERE NOT digital;
