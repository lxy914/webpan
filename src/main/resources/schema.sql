-- WebPan database schema (SQLite).
--
-- Executed on every startup by Spring's SQL init (spring.sql.init.mode=always).
-- All statements are idempotent, so databases created by the previous
-- Hibernate ddl-auto=update setup are left untouched.
--
-- LocalDateTime columns are stored as epoch milliseconds (INTEGER), matching
-- the format the old Hibernate SQLite dialect produced. Booleans are stored
-- as 0/1 INTEGER.
--
-- Unique indexes on media tables are created by MediaIndexMigration (which
-- first de-duplicates legacy rows); they are intentionally not created here
-- so a startup never fails on a database that still contains duplicates.

create table if not exists mount (
    id integer primary key,
    name varchar(128) not null,
    physical_path varchar(1024) not null,
    virtual_path varchar(512) not null unique,
    album_enabled boolean not null,
    sort_order integer not null,
    last_scan_at timestamp,
    last_full_sweep_at timestamp,
    created_at timestamp not null
);

create table if not exists media_item (
    id integer primary key,
    mount_id bigint not null,
    rel_path varchar(1024) not null,
    parent_path varchar(1024),
    name varchar(512) not null,
    kind varchar(16) not null,
    mime_type varchar(128),
    file_size bigint not null,
    file_modified timestamp,
    taken_at timestamp not null,
    taken_source varchar(16),
    width integer,
    height integer,
    duration_ms bigint,
    orientation integer,
    meta_version integer
);

create table if not exists media_dir_state (
    id integer primary key,
    mount_id bigint not null,
    rel_path varchar(1024) not null,
    dir_modified timestamp not null,
    entry_count integer not null,
    child_dir_count integer not null,
    checked_at timestamp not null
);

create table if not exists share (
    id integer primary key,
    token varchar(32) not null unique,
    virtual_path varchar(1024) not null,
    file_name varchar(512),
    directory boolean not null,
    created_at timestamp not null,
    expires_at timestamp,
    access_code varchar(64),
    download_count bigint not null
);

create table if not exists recycle_item (
    id integer primary key,
    mount_id bigint not null,
    rel_path varchar(1024) not null,
    name varchar(512) not null,
    directory boolean not null,
    size bigint not null,
    deleted_at timestamp not null,
    recycle_path varchar(512) not null
);

create table if not exists upload_session (
    id varchar(32) primary key,
    dir_virtual_path varchar(1024) not null,
    file_name varchar(512) not null,
    file_size bigint not null,
    chunk_size bigint not null,
    total_chunks integer not null,
    created_at timestamp not null,
    mtime bigint
);

create table if not exists api_token (
    id integer primary key,
    name varchar(100) not null,
    token_hash varchar(64) not null unique,
    created_at timestamp not null,
    last_used_at timestamp
);

create table if not exists playback_progress (
    id integer primary key,
    virtual_path varchar(1024) not null,
    position_ms bigint not null,
    duration_ms bigint,
    updated_at timestamp not null
);

-- Note: idx_media_mount_parent is created by SchemaUpgrade after it has added
-- the parent_path column to databases created by very old versions.

create index if not exists idx_media_taken on media_item (taken_at, id);
create index if not exists idx_recycle_deleted on recycle_item (deleted_at);
create index if not exists idx_upload_lookup on upload_session (dir_virtual_path, file_name, file_size);
create index if not exists idx_playback_path on playback_progress (virtual_path);
