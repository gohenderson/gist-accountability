-- Gist's database (gist.db), the same on Android (Db.kt) and the iPhone (GistDB.swift).
-- Both apps' tests check their schema against this file. Statements end with ';'.

CREATE TABLE profile (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    position INTEGER NOT NULL);

CREATE TABLE app_state (
    key TEXT PRIMARY KEY,
    value TEXT);

CREATE TABLE setting (
    profile_id TEXT NOT NULL,
    ns TEXT NOT NULL,
    key TEXT NOT NULL,
    type TEXT NOT NULL,
    value TEXT,
    PRIMARY KEY (profile_id, ns, key));

CREATE TABLE checkin (
    profile_id TEXT NOT NULL,
    id TEXT NOT NULL,
    position INTEGER NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('checkin', 'task')),
    name TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    category TEXT NOT NULL DEFAULT '',
    enabled INTEGER NOT NULL,
    about_yesterday INTEGER NOT NULL,
    commitment TEXT NOT NULL,
    alert TEXT NOT NULL CHECK (alert IN ('sound', 'vibrate', 'quiet')),
    sound_uri TEXT,
    sound_title TEXT NOT NULL DEFAULT '',
    snooze_minutes INTEGER NOT NULL,
    voice_source TEXT NOT NULL,
    voice_text TEXT NOT NULL DEFAULT '',
    voice_headphones_only INTEGER NOT NULL,
    repeat_kind TEXT NOT NULL,
    repeat_days INTEGER NOT NULL DEFAULT 0,
    repeat_date TEXT,
    background_kind TEXT NOT NULL,
    background_interval_sec INTEGER NOT NULL,
    background_caption TEXT NOT NULL DEFAULT '',
    time_commitment TEXT NOT NULL DEFAULT '',
    follows_up_id TEXT,
    assignee TEXT NOT NULL DEFAULT '',
    done_at INTEGER,
    done_by TEXT,
    backlog_at INTEGER,
    linked_from TEXT,
    linked_assignee TEXT NOT NULL DEFAULT '',
    linked_gone INTEGER NOT NULL DEFAULT 0,
    linked_done_at INTEGER,
    updated_at INTEGER,
    is_note INTEGER NOT NULL DEFAULT 0,
    note_id TEXT,
    PRIMARY KEY (profile_id, id));

CREATE TABLE checkin_trigger (
    profile_id TEXT NOT NULL,
    checkin_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    kind TEXT NOT NULL,
    hour INTEGER,
    minute INTEGER,
    repeat_kind TEXT,
    repeat_days INTEGER,
    repeat_date TEXT,
    where_mode TEXT NOT NULL,
    place_name TEXT,
    place_lat REAL,
    place_lon REAL,
    place_radius_m INTEGER,
    window_start_min INTEGER,
    window_end_min INTEGER,
    once_per_day INTEGER NOT NULL,
    min_run_minutes INTEGER NOT NULL,
    PRIMARY KEY (profile_id, checkin_id, position),
    FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE);

CREATE TABLE step (
    profile_id TEXT NOT NULL,
    checkin_id TEXT NOT NULL,
    position INTEGER NOT NULL,
    id TEXT NOT NULL,
    kind TEXT NOT NULL,
    math_count INTEGER NOT NULL,
    math_level INTEGER NOT NULL,
    scan_code TEXT,
    scan_label TEXT NOT NULL DEFAULT '',
    pick_count INTEGER NOT NULL,
    PRIMARY KEY (profile_id, checkin_id, position),
    FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE);

CREATE TABLE question (
    profile_id TEXT NOT NULL,
    checkin_id TEXT NOT NULL,
    step_position INTEGER NOT NULL,
    position INTEGER NOT NULL,
    id TEXT NOT NULL,
    text TEXT NOT NULL,
    type TEXT NOT NULL,
    yes_is_good INTEGER NOT NULL,
    PRIMARY KEY (profile_id, checkin_id, step_position, position),
    FOREIGN KEY (profile_id, checkin_id, step_position) REFERENCES step (profile_id, checkin_id, position) ON DELETE CASCADE);

CREATE TABLE checkin_share (
    profile_id TEXT NOT NULL,
    checkin_id TEXT NOT NULL,
    connection_id TEXT NOT NULL,
    PRIMARY KEY (profile_id, checkin_id, connection_id),
    FOREIGN KEY (profile_id, checkin_id) REFERENCES checkin (profile_id, id) ON DELETE CASCADE);

CREATE TABLE slot_result (
    profile_id TEXT NOT NULL,
    checkin_id TEXT NOT NULL,
    day TEXT NOT NULL,
    time TEXT NOT NULL,
    status TEXT NOT NULL,
    early INTEGER NOT NULL DEFAULT 0,
    soft INTEGER NOT NULL DEFAULT 0,
    rang_at INTEGER,
    took_start_s INTEGER,
    took_steps_s INTEGER,
    changed_at INTEGER,
    extra TEXT,
    PRIMARY KEY (profile_id, checkin_id, day, time));

CREATE INDEX slot_result_day ON slot_result (profile_id, day);

CREATE TABLE answer (
    profile_id TEXT NOT NULL,
    checkin_id TEXT NOT NULL,
    day TEXT NOT NULL,
    time TEXT NOT NULL,
    question_id TEXT NOT NULL,
    yes_no INTEGER,
    value TEXT,
    PRIMARY KEY (profile_id, checkin_id, day, time, question_id),
    FOREIGN KEY (profile_id, checkin_id, day, time) REFERENCES slot_result (profile_id, checkin_id, day, time) ON DELETE CASCADE);

CREATE TABLE pending (
    profile_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    checkin_id TEXT NOT NULL,
    day TEXT NOT NULL,
    time TEXT NOT NULL,
    practice INTEGER NOT NULL,
    PRIMARY KEY (profile_id, checkin_id, day, time, practice));

CREATE TABLE deleted_item (
    profile_id TEXT NOT NULL,
    item_id TEXT NOT NULL,
    deleted_at INTEGER NOT NULL,
    PRIMARY KEY (profile_id, item_id));

-- Comments on check-ins, tasks and notes. thread: a check-in's id, or "<connection id>/<their
-- id>" for something a connection shares. mine: written by you (any of your devices); via: the
-- connection it came through ('' for yours). got_at: when it reached this device (what "new"
-- goes by). A deleted comment stays as a blank tombstone so the delete spreads.
CREATE TABLE comment (
    profile_id TEXT NOT NULL,
    id TEXT NOT NULL,
    thread TEXT NOT NULL,
    text TEXT NOT NULL,
    author_name TEXT NOT NULL DEFAULT '',
    mine INTEGER NOT NULL,
    via TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    deleted INTEGER NOT NULL DEFAULT 0,
    got_at INTEGER NOT NULL,
    PRIMARY KEY (profile_id, id));

CREATE INDEX comment_thread ON comment (profile_id, thread);

-- Effects a command asked for that the app hasn't carried out yet (shared/core/CONTRACT.md,
-- "Effects"): one row per thing to bring up to date (kind: alarm, notification, sync, …; key:
-- which one). Writing it again replaces the payload and raises seq; the app deletes it with
-- seq <= the one it carried out. failures: tries that failed (shown in Diagnostics).
CREATE TABLE pending_effect (
    profile_id TEXT NOT NULL,
    kind TEXT NOT NULL,
    key TEXT NOT NULL,
    seq INTEGER NOT NULL,
    payload TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (profile_id, kind, key));
