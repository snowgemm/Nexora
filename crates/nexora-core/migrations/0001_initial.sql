-- Initial Nexora local metadata schema.
-- Game files and user content remain outside SQLite.

CREATE TABLE installations (
    id TEXT PRIMARY KEY NOT NULL CHECK (length(id) BETWEEN 1 AND 128),
    edition TEXT NOT NULL CHECK (edition IN ('java', 'bedrock')),
    platform TEXT NOT NULL CHECK (platform IN ('android', 'windows', 'linux', 'macos')),
    display_name TEXT NOT NULL CHECK (length(trim(display_name)) BETWEEN 1 AND 256),
    version TEXT CHECK (version IS NULL OR length(version) <= 128),
    readiness TEXT NOT NULL CHECK (readiness IN (
        'ready', 'needs_storage_permission', 'metadata_incomplete', 'unsupported'
    )),
    created_at_ms INTEGER NOT NULL CHECK (created_at_ms >= 0),
    updated_at_ms INTEGER NOT NULL CHECK (updated_at_ms >= created_at_ms)
) STRICT;

CREATE INDEX installations_edition_platform_idx
    ON installations (edition, platform, display_name COLLATE NOCASE);

CREATE TABLE operations (
    id TEXT PRIMARY KEY NOT NULL CHECK (length(id) BETWEEN 1 AND 128),
    kind TEXT NOT NULL CHECK (kind IN (
        'installation_scan', 'archive_inspection', 'archive_extraction',
        'import', 'export', 'backup', 'restore', 'package_inspection'
    )),
    status TEXT NOT NULL CHECK (status IN (
        'queued', 'running', 'succeeded', 'failed', 'cancelled'
    )),
    progress_current INTEGER NOT NULL DEFAULT 0 CHECK (progress_current >= 0),
    progress_total INTEGER CHECK (
        progress_total IS NULL OR
        (progress_total >= 0 AND progress_current <= progress_total)
    ),
    message TEXT CHECK (message IS NULL OR length(message) <= 1024),
    error_code TEXT CHECK (error_code IS NULL OR length(error_code) <= 128),
    error_message TEXT CHECK (error_message IS NULL OR length(error_message) <= 4096),
    created_at_ms INTEGER NOT NULL CHECK (created_at_ms >= 0),
    updated_at_ms INTEGER NOT NULL CHECK (updated_at_ms >= created_at_ms),
    finished_at_ms INTEGER CHECK (finished_at_ms IS NULL OR finished_at_ms >= created_at_ms),
    CHECK (
        (status IN ('queued', 'running')
            AND finished_at_ms IS NULL AND error_code IS NULL AND error_message IS NULL)
        OR
        (status IN ('succeeded', 'cancelled')
            AND finished_at_ms IS NOT NULL AND error_code IS NULL AND error_message IS NULL)
        OR
        (status = 'failed'
            AND finished_at_ms IS NOT NULL AND error_code IS NOT NULL AND error_message IS NOT NULL)
    )
) STRICT;

CREATE INDEX operations_history_idx ON operations (created_at_ms DESC, id DESC);
