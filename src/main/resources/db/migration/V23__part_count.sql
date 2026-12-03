-- Part count ledger. Operational rows are created through permission-checked services;
-- this migration intentionally adds no production assemblies, shipments, or orders.

CREATE TABLE part_assemblies (
    id         TEXT PRIMARY KEY NOT NULL,
    name       TEXT NOT NULL UNIQUE,
    created_at TEXT NOT NULL
);

CREATE TABLE part_lines (
    assembly_id       TEXT    NOT NULL REFERENCES part_assemblies (id) ON DELETE CASCADE,
    part_key          TEXT    NOT NULL,
    part_no           TEXT    NOT NULL,
    qty_per_assembly  INTEGER NOT NULL CHECK (qty_per_assembly > 0),
    note              TEXT    NOT NULL DEFAULT '',
    sort_order        INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (assembly_id, part_key)
);
CREATE INDEX idx_part_lines_part_key ON part_lines (part_key);

CREATE TABLE part_shipments (
    id            TEXT PRIMARY KEY NOT NULL,
    label         TEXT    NOT NULL,
    shipment_date TEXT    NOT NULL,
    status        TEXT    NOT NULL DEFAULT 'Expected'
                              CHECK (status IN ('Expected', 'Received')),
    is_opening_balance INTEGER NOT NULL DEFAULT 0 CHECK (is_opening_balance IN (0, 1)),
    created_at    TEXT    NOT NULL
);
CREATE UNIQUE INDEX idx_part_shipments_one_opening_balance
    ON part_shipments (is_opening_balance) WHERE is_opening_balance = 1;

CREATE TABLE part_shipment_qty (
    shipment_id  TEXT    NOT NULL REFERENCES part_shipments (id) ON DELETE CASCADE,
    part_key     TEXT    NOT NULL,
    expected_qty INTEGER NOT NULL DEFAULT 0 CHECK (expected_qty >= 0),
    counted_qty  INTEGER NOT NULL DEFAULT 0 CHECK (counted_qty >= 0),
    PRIMARY KEY (shipment_id, part_key)
);

CREATE TABLE part_orders (
    id         TEXT PRIMARY KEY NOT NULL,
    project_id INTEGER REFERENCES projects (id) ON DELETE SET NULL,
    label      TEXT    NOT NULL,
    order_date TEXT    NOT NULL,
    created_at TEXT    NOT NULL
);

CREATE TABLE part_order_items (
    id         TEXT PRIMARY KEY NOT NULL,
    order_id   TEXT    NOT NULL REFERENCES part_orders (id) ON DELETE CASCADE,
    assembly_id TEXT   NOT NULL REFERENCES part_assemblies (id) ON DELETE RESTRICT,
    assemblies INTEGER NOT NULL CHECK (assemblies > 0)
);

CREATE TABLE part_allocations (
    shipment_id  TEXT    NOT NULL REFERENCES part_shipments (id) ON DELETE CASCADE,
    order_item_id TEXT   NOT NULL REFERENCES part_order_items (id) ON DELETE CASCADE,
    part_key     TEXT    NOT NULL,
    qty          INTEGER NOT NULL CHECK (qty >= 0),
    PRIMARY KEY (shipment_id, order_item_id, part_key)
);

CREATE TABLE part_rejects (
    id          TEXT PRIMARY KEY NOT NULL,
    part_key    TEXT    NOT NULL,
    part_no     TEXT    NOT NULL,
    description TEXT    NOT NULL DEFAULT '',
    shipment_id TEXT    NOT NULL REFERENCES part_shipments (id) ON DELETE RESTRICT,
    qty         INTEGER NOT NULL CHECK (qty > 0),
    reason      TEXT    NOT NULL,
    reject_date TEXT    NOT NULL,
    created_at  TEXT    NOT NULL
);
CREATE INDEX idx_part_rejects_part_key ON part_rejects (part_key);

INSERT INTO role_permissions (role_id, permission) VALUES
    (1, 'view_part_count'), (1, 'manage_part_count'),
    (2, 'view_part_count'), (2, 'manage_part_count'),
    (3, 'view_part_count'), (3, 'manage_part_count');
