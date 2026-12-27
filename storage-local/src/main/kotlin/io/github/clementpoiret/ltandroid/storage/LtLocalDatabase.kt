package io.github.clementpoiret.ltandroid.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

private const val SCHEMA_VERSION = 1

/** Keyed by the version a migration upgrades from. */
internal typealias Migrations = Map<Int, (SQLiteDatabase) -> Unit>

private val MIGRATIONS: Migrations = emptyMap()

private val SCHEMA_V1 =
    listOf(
        """
        CREATE TABLE personal_dictionary (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            word TEXT NOT NULL,
            normalized_key TEXT NOT NULL,
            language_tag TEXT,
            case_sensitive INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL
        )
        """,
        """
        CREATE UNIQUE INDEX idx_dict_lookup
            ON personal_dictionary(normalized_key, case_sensitive, COALESCE(language_tag, ''))
        """,
        """
        CREATE TABLE app_policies (
            package_name TEXT PRIMARY KEY,
            enabled INTEGER NOT NULL DEFAULT 0,
            force_read_only INTEGER NOT NULL DEFAULT 0,
            default_language TEXT,
            casual_chat_preset INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL
        )
        """,
        """
        CREATE TABLE disabled_rules (
            rule_id TEXT NOT NULL,
            scope_package TEXT,
            created_at INTEGER NOT NULL
        )
        """,
        """
        CREATE UNIQUE INDEX idx_disabled_rules_unique
            ON disabled_rules(rule_id, COALESCE(scope_package, ''))
        """,
    ).map { it.trimIndent() }

/** Personal dictionary, app policies and disabled rules. Use it through [LocalRepositories]. */
class LtLocalDatabase internal constructor(
    context: Context,
    name: String,
    private val schemaVersion: Int = SCHEMA_VERSION,
    private val migrations: Migrations = MIGRATIONS,
) : SQLiteOpenHelper(context, name, null, schemaVersion) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    constructor(context: Context) : this(context, "lt_local.db")

    /** New databases take the same path as upgraded ones, so both always end up with the same schema. */
    override fun onCreate(db: SQLiteDatabase) {
        SCHEMA_V1.forEach(db::execSQL)
        onUpgrade(db, oldVersion = 1, newVersion = schemaVersion)
    }

    /** [SQLiteOpenHelper] wraps this in a transaction, so a failing migration leaves the old schema untouched. */
    override fun onUpgrade(
        db: SQLiteDatabase,
        oldVersion: Int,
        newVersion: Int,
    ) {
        for (version in oldVersion until newVersion) {
            val migration = checkNotNull(migrations[version]) { "No migration from schema version $version" }
            migration(db)
        }
    }
}
