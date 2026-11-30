-- Extend installation records with a stable provider and an opaque location reference.
-- Existing v1 records migrate as manually registered profiles; no game files are touched.

ALTER TABLE installations
    ADD COLUMN provider_id TEXT NOT NULL DEFAULT 'manual'
    CHECK (
        length(provider_id) BETWEEN 1 AND 64
        AND substr(provider_id, 1, 1) GLOB '[a-z0-9]'
        AND provider_id NOT GLOB '*[^a-z0-9._-]*'
    );

ALTER TABLE installations
    ADD COLUMN location_ref TEXT
    CHECK (
        location_ref IS NULL
        OR (
            length(location_ref) BETWEEN 1 AND 4096
            AND trim(location_ref) <> ''
            AND instr(location_ref, char(10)) = 0
            AND instr(location_ref, char(13)) = 0
        )
    );

CREATE INDEX installations_provider_idx
    ON installations (provider_id, edition, platform, display_name COLLATE NOCASE);
