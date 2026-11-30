//! SQLite persistence for Nexora's local metadata and operation history.

use crate::model::{
    GameEdition, InstallationId, InstallationLocation, InstallationProviderBinding,
    InstallationProviderId, InstallationReadiness, InstallationRecord, ModelError, Platform,
};
use rusqlite::types::Type;
use rusqlite::{Connection, OptionalExtension, Row, TransactionBehavior, params};
use std::error::Error;
use std::fmt;
use std::io;
use std::path::Path;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const APPLICATION_ID: i32 = 0x4E45_584F;
const CURRENT_SCHEMA_VERSION: i32 = 2;
const MAX_PAGE_SIZE: usize = 500;
const MAX_MESSAGE_CHARS: usize = 1_024;
const MAX_ERROR_CODE_CHARS: usize = 128;
const MAX_ERROR_MESSAGE_CHARS: usize = 4_096;
const INSTALLATION_COLUMNS: &str =
    "id, edition, platform, display_name, version, readiness, provider_id, location_ref";
const OPERATION_COLUMNS: &str = "id, kind, status, progress_current, progress_total, message, error_code, \
    error_message, created_at_ms, updated_at_ms, finished_at_ms";

#[derive(Debug)]
pub enum StorageError {
    Sqlite(rusqlite::Error),
    ClockBeforeUnixEpoch,
    TimestampOutOfRange,
    ForeignDatabase {
        application_id: i32,
    },
    UninitializedDatabaseNotEmpty,
    UnsupportedSchemaVersion {
        found: i32,
        supported: i32,
    },
    InvalidSchemaVersion {
        found: i32,
    },
    InvalidIdentifier {
        field: &'static str,
    },
    ValueTooLong {
        field: &'static str,
        max_chars: usize,
    },
    CounterOutOfRange {
        field: &'static str,
    },
    OperationNotFound(String),
    InvalidOperationState {
        id: String,
        actual_status: String,
        action: &'static str,
    },
    InvalidProgress {
        current: u64,
        total: u64,
    },
    InvalidPageLimit {
        limit: usize,
        max: usize,
    },
}

impl fmt::Display for StorageError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Sqlite(error) => write!(f, "SQLite operation failed: {error}"),
            Self::ClockBeforeUnixEpoch => {
                f.write_str("system clock is earlier than the Unix epoch")
            }
            Self::TimestampOutOfRange => {
                f.write_str("timestamp does not fit in a signed 64-bit integer")
            }
            Self::ForeignDatabase { application_id } => {
                write!(
                    f,
                    "database belongs to another application (application_id={application_id})"
                )
            }
            Self::UninitializedDatabaseNotEmpty => f.write_str(
                "database has no Nexora identity but already contains application tables",
            ),
            Self::UnsupportedSchemaVersion { found, supported } => {
                write!(
                    f,
                    "database schema version {found} is newer than supported version {supported}"
                )
            }
            Self::InvalidSchemaVersion { found } => {
                write!(f, "database schema version {found} is invalid")
            }
            Self::InvalidIdentifier { field } => {
                write!(f, "{field} must contain 1-128 permitted ASCII characters")
            }
            Self::ValueTooLong { field, max_chars } => {
                write!(f, "{field} exceeds the {max_chars}-character limit")
            }
            Self::CounterOutOfRange { field } => {
                write!(f, "{field} exceeds SQLite's signed 64-bit integer range")
            }
            Self::OperationNotFound(id) => write!(f, "operation '{id}' does not exist"),
            Self::InvalidOperationState {
                id,
                actual_status,
                action,
            } => {
                write!(
                    f,
                    "cannot {action} operation '{id}' while its status is '{actual_status}'"
                )
            }
            Self::InvalidProgress { current, total } => {
                write!(
                    f,
                    "operation progress {current} exceeds its total of {total}"
                )
            }
            Self::InvalidPageLimit { limit, max } => {
                write!(f, "page size must be between 1 and {max}; received {limit}")
            }
        }
    }
}

impl Error for StorageError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::Sqlite(error) => Some(error),
            _ => None,
        }
    }
}

impl From<rusqlite::Error> for StorageError {
    fn from(error: rusqlite::Error) -> Self {
        Self::Sqlite(error)
    }
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum OperationIdError {
    Empty,
    InvalidCharacters,
    TooLong,
}

impl fmt::Display for OperationIdError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Empty => f.write_str("operation ID cannot be empty"),
            Self::InvalidCharacters => f.write_str("operation ID contains unsupported characters"),
            Self::TooLong => f.write_str("operation ID cannot exceed 128 bytes"),
        }
    }
}

impl Error for OperationIdError {}

#[derive(Debug, Clone, Eq, Hash, PartialEq)]
pub struct OperationId(String);

impl OperationId {
    pub fn new(value: impl Into<String>) -> Result<Self, OperationIdError> {
        let value = value.into();
        if value.is_empty() {
            return Err(OperationIdError::Empty);
        }
        if value.len() > 128 {
            return Err(OperationIdError::TooLong);
        }
        if !value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-' | b':'))
        {
            return Err(OperationIdError::InvalidCharacters);
        }
        Ok(Self(value))
    }

    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for OperationId {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum OperationKind {
    InstallationScan,
    ArchiveInspection,
    ArchiveExtraction,
    Import,
    Export,
    Backup,
    Restore,
    PackageInspection,
}

impl OperationKind {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::InstallationScan => "installation_scan",
            Self::ArchiveInspection => "archive_inspection",
            Self::ArchiveExtraction => "archive_extraction",
            Self::Import => "import",
            Self::Export => "export",
            Self::Backup => "backup",
            Self::Restore => "restore",
            Self::PackageInspection => "package_inspection",
        }
    }

    fn from_db(value: &str) -> Option<Self> {
        match value {
            "installation_scan" => Some(Self::InstallationScan),
            "archive_inspection" => Some(Self::ArchiveInspection),
            "archive_extraction" => Some(Self::ArchiveExtraction),
            "import" => Some(Self::Import),
            "export" => Some(Self::Export),
            "backup" => Some(Self::Backup),
            "restore" => Some(Self::Restore),
            "package_inspection" => Some(Self::PackageInspection),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum OperationStatus {
    Queued,
    Running,
    Succeeded,
    Failed,
    Cancelled,
}

impl OperationStatus {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Queued => "queued",
            Self::Running => "running",
            Self::Succeeded => "succeeded",
            Self::Failed => "failed",
            Self::Cancelled => "cancelled",
        }
    }

    fn from_db(value: &str) -> Option<Self> {
        match value {
            "queued" => Some(Self::Queued),
            "running" => Some(Self::Running),
            "succeeded" => Some(Self::Succeeded),
            "failed" => Some(Self::Failed),
            "cancelled" => Some(Self::Cancelled),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct OperationRecord {
    pub id: OperationId,
    pub kind: OperationKind,
    pub status: OperationStatus,
    pub progress_current: u64,
    pub progress_total: Option<u64>,
    pub message: Option<String>,
    pub error_code: Option<String>,
    pub error_message: Option<String>,
    pub created_at_ms: i64,
    pub updated_at_ms: i64,
    pub finished_at_ms: Option<i64>,
}

/// One SQLite connection. Keep it on a storage worker; it is not Sync.
pub struct Storage {
    connection: Connection,
}

impl Storage {
    /// Opens a database file, validates its Nexora identity, and applies migrations.
    pub fn open(path: impl AsRef<Path>) -> Result<Self, StorageError> {
        Self::from_connection(Connection::open(path)?)
    }

    /// Creates an in-memory database with the same schema and connection settings.
    pub fn in_memory() -> Result<Self, StorageError> {
        Self::from_connection(Connection::open_in_memory()?)
    }

    fn from_connection(mut connection: Connection) -> Result<Self, StorageError> {
        connection.busy_timeout(Duration::from_secs(5))?;
        connection.pragma_update(None, "foreign_keys", true)?;
        connection.pragma_update(None, "trusted_schema", false)?;
        let foreign_keys: bool =
            connection.pragma_query_value(None, "foreign_keys", |row| row.get(0))?;
        if !foreign_keys {
            return Err(StorageError::Sqlite(rusqlite::Error::InvalidQuery));
        }
        migrate(&mut connection)?;
        Ok(Self { connection })
    }

    pub fn schema_version(&self) -> Result<i32, StorageError> {
        Ok(self
            .connection
            .pragma_query_value(None, "user_version", |row| row.get(0))?)
    }

    /// Upserts installation metadata without touching the referenced game files.
    pub fn save_installation(
        &mut self,
        installation: &InstallationRecord,
    ) -> Result<(), StorageError> {
        validate_text("installation display name", &installation.display_name, 256)?;
        if let Some(version) = installation.version.as_deref() {
            validate_text("installation version", version, 128)?;
        }
        let now = unix_time_ms()?;
        self.connection.execute(
            "INSERT INTO installations
             (id, edition, platform, display_name, version, readiness,
              provider_id, location_ref, created_at_ms, updated_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?9)
             ON CONFLICT(id) DO UPDATE SET
                edition = excluded.edition,
                platform = excluded.platform,
                display_name = excluded.display_name,
                version = excluded.version,
                readiness = excluded.readiness,
                provider_id = excluded.provider_id,
                location_ref = excluded.location_ref,
                updated_at_ms = MAX(installations.updated_at_ms + 1, excluded.updated_at_ms)",
            params![
                installation.id.as_str(),
                edition_to_db(installation.edition),
                platform_to_db(installation.platform),
                installation.display_name,
                installation.version,
                readiness_to_db(installation.readiness),
                installation.provider.id.as_str(),
                installation
                    .provider
                    .location
                    .as_ref()
                    .map(InstallationLocation::as_str),
                now
            ],
        )?;
        Ok(())
    }

    pub fn get_installation(
        &self,
        id: &InstallationId,
    ) -> Result<Option<InstallationRecord>, StorageError> {
        let sql = format!("SELECT {INSTALLATION_COLUMNS} FROM installations WHERE id = ?1");
        Ok(self
            .connection
            .query_row(&sql, [id.as_str()], map_installation)
            .optional()?)
    }

    pub fn list_installations(&self) -> Result<Vec<InstallationRecord>, StorageError> {
        let sql = format!(
            "SELECT {INSTALLATION_COLUMNS} FROM installations ORDER BY display_name COLLATE NOCASE, id"
        );
        let mut statement = self.connection.prepare(&sql)?;
        let rows = statement.query_map([], map_installation)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Lists only records owned by the requested provider adapter.
    pub fn list_installations_by_provider(
        &self,
        provider_id: &InstallationProviderId,
    ) -> Result<Vec<InstallationRecord>, StorageError> {
        let sql = format!(
            "SELECT {INSTALLATION_COLUMNS} FROM installations WHERE provider_id = ?1 ORDER BY display_name COLLATE NOCASE, id"
        );
        let mut statement = self.connection.prepare(&sql)?;
        let rows = statement.query_map([provider_id.as_str()], map_installation)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Deletes only the local metadata row; game files remain untouched.
    pub fn remove_installation(&mut self, id: &InstallationId) -> Result<bool, StorageError> {
        Ok(self
            .connection
            .execute("DELETE FROM installations WHERE id = ?1", [id.as_str()])?
            == 1)
    }

    pub fn create_operation(
        &mut self,
        id: OperationId,
        kind: OperationKind,
        message: Option<&str>,
    ) -> Result<OperationRecord, StorageError> {
        if let Some(message) = message {
            validate_text("operation message", message, MAX_MESSAGE_CHARS)?;
        }
        let now = unix_time_ms()?;
        self.connection.execute(
            "INSERT INTO operations
             (id, kind, status, progress_current, progress_total, message,
              error_code, error_message, created_at_ms, updated_at_ms, finished_at_ms)
             VALUES (?1, ?2, 'queued', 0, NULL, ?3, NULL, NULL, ?4, ?4, NULL)",
            params![id.as_str(), kind.as_str(), message, now],
        )?;
        self.get_operation(&id)?
            .ok_or_else(|| StorageError::OperationNotFound(id.to_string()))
    }

    pub fn start_operation(&mut self, id: &OperationId) -> Result<OperationRecord, StorageError> {
        let now = unix_time_ms()?;
        let changed = self.connection.execute(
            "UPDATE operations
             SET status = 'running', updated_at_ms = MAX(updated_at_ms + 1, ?2)
             WHERE id = ?1 AND status = 'queued'",
            params![id.as_str(), now],
        )?;
        self.ensure_operation_updated(id, changed, "start")?;
        self.get_operation(id)?
            .ok_or_else(|| StorageError::OperationNotFound(id.to_string()))
    }

    pub fn update_operation_progress(
        &mut self,
        id: &OperationId,
        current: u64,
        total: Option<u64>,
        message: Option<&str>,
    ) -> Result<OperationRecord, StorageError> {
        if let Some(total) = total
            && current > total
        {
            return Err(StorageError::InvalidProgress { current, total });
        }
        if let Some(message) = message {
            validate_text("operation message", message, MAX_MESSAGE_CHARS)?;
        }
        let current = to_sqlite_counter("progress current", current)?;
        let total = total
            .map(|value| to_sqlite_counter("progress total", value))
            .transpose()?;
        let now = unix_time_ms()?;
        let changed = self.connection.execute(
            "UPDATE operations
             SET progress_current = ?2, progress_total = ?3, message = ?4,
                 updated_at_ms = MAX(updated_at_ms + 1, ?5)
             WHERE id = ?1 AND status = 'running'",
            params![id.as_str(), current, total, message, now],
        )?;
        self.ensure_operation_updated(id, changed, "update progress for")?;
        self.get_operation(id)?
            .ok_or_else(|| StorageError::OperationNotFound(id.to_string()))
    }

    pub fn complete_operation(
        &mut self,
        id: &OperationId,
    ) -> Result<OperationRecord, StorageError> {
        let now = unix_time_ms()?;
        let changed = self.connection.execute(
            "UPDATE operations
             SET status = 'succeeded',
                 progress_current = COALESCE(progress_total, progress_current),
                 updated_at_ms = MAX(updated_at_ms + 1, ?2),
                 finished_at_ms = MAX(updated_at_ms + 1, ?2)
             WHERE id = ?1 AND status = 'running'",
            params![id.as_str(), now],
        )?;
        self.ensure_operation_updated(id, changed, "complete")?;
        self.get_operation(id)?
            .ok_or_else(|| StorageError::OperationNotFound(id.to_string()))
    }

    pub fn fail_operation(
        &mut self,
        id: &OperationId,
        error_code: &str,
        error_message: &str,
    ) -> Result<OperationRecord, StorageError> {
        validate_text("operation error code", error_code, MAX_ERROR_CODE_CHARS)?;
        validate_text(
            "operation error message",
            error_message,
            MAX_ERROR_MESSAGE_CHARS,
        )?;
        if error_code.trim().is_empty() || error_message.trim().is_empty() {
            return Err(StorageError::InvalidIdentifier {
                field: "operation error code and message",
            });
        }
        let now = unix_time_ms()?;
        let changed = self.connection.execute(
            "UPDATE operations
             SET status = 'failed', error_code = ?2, error_message = ?3,
                 updated_at_ms = MAX(updated_at_ms + 1, ?4),
                 finished_at_ms = MAX(updated_at_ms + 1, ?4)
             WHERE id = ?1 AND status = 'running'",
            params![id.as_str(), error_code, error_message, now],
        )?;
        self.ensure_operation_updated(id, changed, "fail")?;
        self.get_operation(id)?
            .ok_or_else(|| StorageError::OperationNotFound(id.to_string()))
    }

    pub fn cancel_operation(&mut self, id: &OperationId) -> Result<OperationRecord, StorageError> {
        let now = unix_time_ms()?;
        let changed = self.connection.execute(
            "UPDATE operations
             SET status = 'cancelled',
                 updated_at_ms = MAX(updated_at_ms + 1, ?2),
                 finished_at_ms = MAX(updated_at_ms + 1, ?2)
             WHERE id = ?1 AND status IN ('queued', 'running')",
            params![id.as_str(), now],
        )?;
        self.ensure_operation_updated(id, changed, "cancel")?;
        self.get_operation(id)?
            .ok_or_else(|| StorageError::OperationNotFound(id.to_string()))
    }

    pub fn get_operation(&self, id: &OperationId) -> Result<Option<OperationRecord>, StorageError> {
        let sql = format!("SELECT {OPERATION_COLUMNS} FROM operations WHERE id = ?1");
        Ok(self
            .connection
            .query_row(&sql, [id.as_str()], map_operation)
            .optional()?)
    }

    pub fn list_operations(&self, limit: usize) -> Result<Vec<OperationRecord>, StorageError> {
        if !(1..=MAX_PAGE_SIZE).contains(&limit) {
            return Err(StorageError::InvalidPageLimit {
                limit,
                max: MAX_PAGE_SIZE,
            });
        }
        let sql = format!(
            "SELECT {OPERATION_COLUMNS} FROM operations ORDER BY created_at_ms DESC, id DESC LIMIT ?1"
        );
        let mut statement = self.connection.prepare(&sql)?;
        let rows = statement.query_map([limit as i64], map_operation)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    fn ensure_operation_updated(
        &self,
        id: &OperationId,
        changed: usize,
        action: &'static str,
    ) -> Result<(), StorageError> {
        if changed == 1 {
            return Ok(());
        }
        let status: Option<String> = self
            .connection
            .query_row(
                "SELECT status FROM operations WHERE id = ?1",
                [id.as_str()],
                |row| row.get(0),
            )
            .optional()?;
        match status {
            None => Err(StorageError::OperationNotFound(id.to_string())),
            Some(actual_status) => Err(StorageError::InvalidOperationState {
                id: id.to_string(),
                actual_status,
                action,
            }),
        }
    }
}

fn migrate(connection: &mut Connection) -> Result<(), StorageError> {
    let application_id: i32 =
        connection.pragma_query_value(None, "application_id", |row| row.get(0))?;
    let version: i32 = connection.pragma_query_value(None, "user_version", |row| row.get(0))?;

    if application_id != 0 && application_id != APPLICATION_ID {
        return Err(StorageError::ForeignDatabase { application_id });
    }
    if version < 0 {
        return Err(StorageError::InvalidSchemaVersion { found: version });
    }
    if version > CURRENT_SCHEMA_VERSION {
        return Err(StorageError::UnsupportedSchemaVersion {
            found: version,
            supported: CURRENT_SCHEMA_VERSION,
        });
    }

    let has_tables: bool = connection.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%')",
        [],
        |row| row.get(0),
    )?;
    if application_id == 0 && (version != 0 || has_tables) {
        return Err(StorageError::UninitializedDatabaseNotEmpty);
    }
    if application_id == APPLICATION_ID && version == 0 && has_tables {
        return Err(StorageError::UninitializedDatabaseNotEmpty);
    }

    if version == 0 {
        let transaction = connection.transaction_with_behavior(TransactionBehavior::Exclusive)?;
        transaction.execute_batch(include_str!("../migrations/0001_initial.sql"))?;
        transaction.execute_batch(&format!(
            "PRAGMA application_id = {APPLICATION_ID}; PRAGMA user_version = 1;"
        ))?;
        transaction.commit()?;
    }

    if version <= 1 {
        let transaction = connection.transaction_with_behavior(TransactionBehavior::Exclusive)?;
        transaction.execute_batch(include_str!("../migrations/0002_installation_provider.sql"))?;
        transaction.execute_batch("PRAGMA user_version = 2;")?;
        transaction.commit()?;
    }

    Ok(())
}

fn unix_time_ms() -> Result<i64, StorageError> {
    let elapsed = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_err(|_| StorageError::ClockBeforeUnixEpoch)?;
    i64::try_from(elapsed.as_millis()).map_err(|_| StorageError::TimestampOutOfRange)
}

fn validate_text(field: &'static str, value: &str, max_chars: usize) -> Result<(), StorageError> {
    if value.chars().count() > max_chars {
        return Err(StorageError::ValueTooLong { field, max_chars });
    }
    Ok(())
}

fn to_sqlite_counter(field: &'static str, value: u64) -> Result<i64, StorageError> {
    i64::try_from(value).map_err(|_| StorageError::CounterOutOfRange { field })
}

const fn edition_to_db(value: GameEdition) -> &'static str {
    match value {
        GameEdition::Java => "java",
        GameEdition::Bedrock => "bedrock",
    }
}

const fn platform_to_db(value: Platform) -> &'static str {
    match value {
        Platform::Android => "android",
        Platform::Windows => "windows",
        Platform::Linux => "linux",
        Platform::MacOs => "macos",
    }
}

const fn readiness_to_db(value: InstallationReadiness) -> &'static str {
    match value {
        InstallationReadiness::Ready => "ready",
        InstallationReadiness::NeedsStoragePermission => "needs_storage_permission",
        InstallationReadiness::MetadataIncomplete => "metadata_incomplete",
        InstallationReadiness::Unsupported => "unsupported",
    }
}

fn map_installation(row: &Row<'_>) -> rusqlite::Result<InstallationRecord> {
    let id_value: String = row.get(0)?;
    let edition_value: String = row.get(1)?;
    let platform_value: String = row.get(2)?;
    let display_name: String = row.get(3)?;
    let version: Option<String> = row.get(4)?;
    let readiness_value: String = row.get(5)?;
    let provider_value: String = row.get(6)?;
    let location_value: Option<String> = row.get(7)?;

    let id = InstallationId::new(id_value).map_err(|error| {
        rusqlite::Error::FromSqlConversionFailure(0, Type::Text, Box::new(error))
    })?;
    let edition = match edition_value.as_str() {
        "java" => GameEdition::Java,
        "bedrock" => GameEdition::Bedrock,
        _ => return Err(invalid_text(1, &edition_value)),
    };
    let platform = match platform_value.as_str() {
        "android" => Platform::Android,
        "windows" => Platform::Windows,
        "linux" => Platform::Linux,
        "macos" => Platform::MacOs,
        _ => return Err(invalid_text(2, &platform_value)),
    };
    let readiness = match readiness_value.as_str() {
        "ready" => InstallationReadiness::Ready,
        "needs_storage_permission" => InstallationReadiness::NeedsStoragePermission,
        "metadata_incomplete" => InstallationReadiness::MetadataIncomplete,
        "unsupported" => InstallationReadiness::Unsupported,
        _ => return Err(invalid_text(5, &readiness_value)),
    };
    let provider_id = InstallationProviderId::new(provider_value).map_err(|error| {
        rusqlite::Error::FromSqlConversionFailure(6, Type::Text, Box::new(error))
    })?;
    let location = location_value
        .map(InstallationLocation::new)
        .transpose()
        .map_err(|error: ModelError| {
            rusqlite::Error::FromSqlConversionFailure(7, Type::Text, Box::new(error))
        })?;

    InstallationRecord::with_provider(
        id,
        edition,
        platform,
        display_name,
        version,
        readiness,
        InstallationProviderBinding::new(provider_id, location),
    )
    .map_err(|error: ModelError| {
        rusqlite::Error::FromSqlConversionFailure(3, Type::Text, Box::new(error))
    })
}

fn map_operation(row: &Row<'_>) -> rusqlite::Result<OperationRecord> {
    let id_value: String = row.get(0)?;
    let kind_value: String = row.get(1)?;
    let status_value: String = row.get(2)?;
    let progress_current: i64 = row.get(3)?;
    let progress_total: Option<i64> = row.get(4)?;
    let message: Option<String> = row.get(5)?;
    let error_code: Option<String> = row.get(6)?;
    let error_message: Option<String> = row.get(7)?;
    let created_at_ms: i64 = row.get(8)?;
    let updated_at_ms: i64 = row.get(9)?;
    let finished_at_ms: Option<i64> = row.get(10)?;

    let id = OperationId::new(id_value).map_err(|error| {
        rusqlite::Error::FromSqlConversionFailure(0, Type::Text, Box::new(error))
    })?;
    let kind = OperationKind::from_db(&kind_value).ok_or_else(|| invalid_text(1, &kind_value))?;
    let status =
        OperationStatus::from_db(&status_value).ok_or_else(|| invalid_text(2, &status_value))?;
    let progress_current =
        u64::try_from(progress_current).map_err(|_| invalid_integer(3, progress_current))?;
    let progress_total = progress_total
        .map(|value| u64::try_from(value).map_err(|_| invalid_integer(4, value)))
        .transpose()?;

    Ok(OperationRecord {
        id,
        kind,
        status,
        progress_current,
        progress_total,
        message,
        error_code,
        error_message,
        created_at_ms,
        updated_at_ms,
        finished_at_ms,
    })
}

fn invalid_text(index: usize, value: &str) -> rusqlite::Error {
    rusqlite::Error::FromSqlConversionFailure(
        index,
        Type::Text,
        Box::new(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("unsupported stored value '{value}'"),
        )),
    )
}

fn invalid_integer(index: usize, value: i64) -> rusqlite::Error {
    rusqlite::Error::FromSqlConversionFailure(
        index,
        Type::Integer,
        Box::new(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("invalid negative integer '{value}'"),
        )),
    )
}

#[cfg(test)]
mod tests {
    use super::{
        APPLICATION_ID, CURRENT_SCHEMA_VERSION, OperationId, OperationIdError, OperationKind,
        OperationStatus, Storage, StorageError,
    };
    use crate::model::{
        GameEdition, InstallationId, InstallationLocation, InstallationProviderBinding,
        InstallationProviderId, InstallationReadiness, InstallationRecord, Platform,
    };
    use rusqlite::Connection;

    fn installation(name: &str) -> InstallationRecord {
        InstallationRecord::new(
            InstallationId::new("bedrock.android.primary").unwrap(),
            GameEdition::Bedrock,
            Platform::Android,
            name,
            Some("1.21.100".to_owned()),
            InstallationReadiness::Ready,
        )
        .unwrap()
    }

    #[test]
    fn creates_schema_and_reopens_without_losing_data() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("nexora.sqlite3");
        {
            let mut storage = Storage::open(&path).unwrap();
            assert_eq!(storage.schema_version().unwrap(), CURRENT_SCHEMA_VERSION);
            storage
                .save_installation(&installation("Bedrock Android"))
                .unwrap();
        }
        let storage = Storage::open(&path).unwrap();
        let id = InstallationId::new("bedrock.android.primary").unwrap();
        assert_eq!(
            storage.get_installation(&id).unwrap().unwrap().display_name,
            "Bedrock Android"
        );
    }

    #[test]
    fn migrates_v1_installations_without_losing_metadata() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("legacy.sqlite3");
        {
            let connection = Connection::open(&path).unwrap();
            connection
                .execute_batch(include_str!("../migrations/0001_initial.sql"))
                .unwrap();
            connection
                .execute(
                    "INSERT INTO installations
                     (id, edition, platform, display_name, version, readiness, created_at_ms, updated_at_ms)
                     VALUES ('java.windows.legacy', 'java', 'windows', 'Legacy Java', '1.21.11', 'ready', 1, 1)",
                    [],
                )
                .unwrap();
            connection
                .pragma_update(None, "application_id", APPLICATION_ID)
                .unwrap();
            connection
                .pragma_update(None, "user_version", 1_i32)
                .unwrap();
        }

        let storage = Storage::open(&path).unwrap();
        assert_eq!(storage.schema_version().unwrap(), CURRENT_SCHEMA_VERSION);
        let id = InstallationId::new("java.windows.legacy").unwrap();
        let record = storage.get_installation(&id).unwrap().unwrap();
        assert_eq!(record.display_name, "Legacy Java");
        assert_eq!(record.version.as_deref(), Some("1.21.11"));
        assert_eq!(record.provider, InstallationProviderBinding::manual());
    }

    #[test]
    fn rejects_database_with_unrelated_tables() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("unrelated.sqlite3");
        let connection = Connection::open(&path).unwrap();
        connection
            .execute("CREATE TABLE unrelated_data (value TEXT)", [])
            .unwrap();
        drop(connection);
        assert!(matches!(
            Storage::open(&path),
            Err(StorageError::UninitializedDatabaseNotEmpty)
        ));
    }

    #[test]
    fn rejects_foreign_application_database() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("foreign.sqlite3");
        let connection = Connection::open(&path).unwrap();
        connection
            .pragma_update(None, "application_id", 123_456_i32)
            .unwrap();
        drop(connection);
        assert!(matches!(
            Storage::open(&path),
            Err(StorageError::ForeignDatabase {
                application_id: 123_456
            })
        ));
    }

    #[test]
    fn rejects_newer_schema() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("future.sqlite3");
        let connection = Connection::open(&path).unwrap();
        connection
            .pragma_update(None, "application_id", APPLICATION_ID)
            .unwrap();
        connection
            .pragma_update(None, "user_version", 999_i32)
            .unwrap();
        drop(connection);
        assert!(matches!(
            Storage::open(&path),
            Err(StorageError::UnsupportedSchemaVersion { found: 999, .. })
        ));
    }

    #[test]
    fn installation_upsert_and_remove_only_change_metadata() {
        let mut storage = Storage::in_memory().unwrap();
        let id = InstallationId::new("bedrock.android.primary").unwrap();
        storage.save_installation(&installation("Initial")).unwrap();
        storage.save_installation(&installation("Renamed")).unwrap();
        assert_eq!(
            storage.get_installation(&id).unwrap().unwrap().display_name,
            "Renamed"
        );
        assert_eq!(storage.list_installations().unwrap().len(), 1);
        assert!(storage.remove_installation(&id).unwrap());
        assert!(!storage.remove_installation(&id).unwrap());
    }

    #[test]
    fn installation_records_round_trip_provider_and_location() {
        let mut storage = Storage::in_memory().unwrap();
        let record = InstallationRecord::with_provider(
            InstallationId::new("java.windows.modpack-a").unwrap(),
            GameEdition::Java,
            Platform::Windows,
            "Modpack A",
            Some("1.21.11".to_owned()),
            InstallationReadiness::Ready,
            InstallationProviderBinding::new(
                InstallationProviderId::new("java.managed").unwrap(),
                Some(InstallationLocation::new("D:\\Games\\Nexora\\instances\\modpack-a").unwrap()),
            ),
        )
        .unwrap();

        storage.save_installation(&record).unwrap();
        let loaded = storage.get_installation(&record.id).unwrap().unwrap();
        assert_eq!(loaded, record);

        let by_provider = storage
            .list_installations_by_provider(&InstallationProviderId::new("java.managed").unwrap())
            .unwrap();
        assert_eq!(by_provider, vec![record]);
        assert!(
            storage
                .list_installations_by_provider(&InstallationProviderId::new("manual").unwrap())
                .unwrap()
                .is_empty()
        );
    }

    #[test]
    fn operation_lifecycle_enforces_state_and_progress() {
        let mut storage = Storage::in_memory().unwrap();
        let id = OperationId::new("archive.extract.001").unwrap();
        let created = storage
            .create_operation(id.clone(), OperationKind::ArchiveExtraction, Some("Queued"))
            .unwrap();
        assert_eq!(created.status, OperationStatus::Queued);
        assert_eq!(
            storage.start_operation(&id).unwrap().status,
            OperationStatus::Running
        );
        let progress = storage
            .update_operation_progress(&id, 4, Some(10), Some("Extracting"))
            .unwrap();
        assert_eq!(progress.progress_current, 4);
        assert!(matches!(
            storage.update_operation_progress(&id, 11, Some(10), None),
            Err(StorageError::InvalidProgress {
                current: 11,
                total: 10
            })
        ));
        let completed = storage.complete_operation(&id).unwrap();
        assert_eq!(completed.status, OperationStatus::Succeeded);
        assert_eq!(completed.progress_current, 10);
        assert!(completed.finished_at_ms.is_some());
        assert!(matches!(
            storage.start_operation(&id),
            Err(StorageError::InvalidOperationState { .. })
        ));
        assert_eq!(storage.list_operations(10).unwrap().len(), 1);
    }

    #[test]
    fn failed_and_cancelled_operations_become_terminal() {
        let mut storage = Storage::in_memory().unwrap();
        let failed_id = OperationId::new("package.inspect.failed").unwrap();
        storage
            .create_operation(failed_id.clone(), OperationKind::PackageInspection, None)
            .unwrap();
        storage.start_operation(&failed_id).unwrap();
        let failed = storage
            .fail_operation(
                &failed_id,
                "INVALID_PACKAGE",
                "Package metadata is incomplete",
            )
            .unwrap();
        assert_eq!(failed.status, OperationStatus::Failed);
        assert_eq!(failed.error_code.as_deref(), Some("INVALID_PACKAGE"));
        assert!(failed.finished_at_ms.is_some());

        let cancelled_id = OperationId::new("archive.import.cancelled").unwrap();
        storage
            .create_operation(cancelled_id.clone(), OperationKind::Import, None)
            .unwrap();
        let cancelled = storage.cancel_operation(&cancelled_id).unwrap();
        assert_eq!(cancelled.status, OperationStatus::Cancelled);
        assert!(cancelled.finished_at_ms.is_some());
    }

    #[test]
    fn operation_ids_reject_unsafe_values() {
        assert_eq!(OperationId::new(""), Err(OperationIdError::Empty));
        assert_eq!(
            OperationId::new("../outside"),
            Err(OperationIdError::InvalidCharacters)
        );
        assert_eq!(
            OperationId::new("x".repeat(129)),
            Err(OperationIdError::TooLong)
        );
    }

    #[test]
    fn operation_history_page_size_is_bounded() {
        let storage = Storage::in_memory().unwrap();
        assert!(matches!(
            storage.list_operations(0),
            Err(StorageError::InvalidPageLimit { limit: 0, .. })
        ));
        assert!(matches!(
            storage.list_operations(501),
            Err(StorageError::InvalidPageLimit { limit: 501, .. })
        ));
    }
}
