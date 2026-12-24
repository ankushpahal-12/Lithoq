package app.platform.client.core.database.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.security.tamper.TamperDetector
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * Silicon SQLCipher 256-bit AES Encrypted Database Engine (Layer 1 & Layer 3 Defense).
 *
 * Configured with maximum cryptographic enforcement:
 * 1. PRAGMA cipher_page_size = 4096: Standard 4KB cryptographic sectors.
 * 2. PRAGMA kdf_iter = 256000: Hardened PBKDF2 iterations to resist ASIC/GPU brute-force.
 * 3. PRAGMA cipher_memory_security = ON: Instructs native C core to overwrite heap page buffers.
 * 4. PRAGMA secure_delete = ON: Overwrite deleted rows with zeroes immediately.
 * 5. PRAGMA journal_mode = WAL: Atomic write-ahead logging preventing plaintext rollback leakage.
 */
class LithoqDatabase private constructor(
    context: Context
) : SQLiteOpenHelper(
    context,
    DATABASE_NAME,
    null,
    DATABASE_VERSION
) {

    companion object {
        const val DATABASE_NAME = "lithoq_sovereign_identity.db"
        const val DATABASE_VERSION = 18

        @Volatile
        private var instance: LithoqDatabase? = null

        /**
         * Hardened cryptographic hooks executed before and after key application.
         * Note: SQLCipher 4.x requires page size / kdf_iter pragmas in postKey (after key derivation).
         */
        private val DATABASE_HOOK = object : SQLiteDatabaseHook {
            override fun preKey(connection: SQLiteConnection?) {
                // Keep preKey empty so SQLCipher 4 native defaults apply before key setup
            }

            override fun postKey(connection: SQLiteConnection?) {
                try {
                    connection?.execute("PRAGMA cipher_page_size = 4096;", null, null)
                    connection?.execute("PRAGMA kdf_iter = 256000;", null, null)
                    connection?.execute("PRAGMA cipher_memory_security = ON;", null, null)
                    connection?.execute("PRAGMA secure_delete = ON;", null, null)
                    connection?.execute("PRAGMA foreign_keys = ON;", null, null)
                    // journal_mode returns a result string ("wal"), so use executeForString
                    connection?.executeForString("PRAGMA journal_mode = WAL;", null, null)
                } catch (_: Exception) {}
            }
        }

        /**
         * Singleton accessor for the encrypted database helper.
         */
        fun getInstance(context: Context): LithoqDatabase {
            return instance ?: synchronized(this) {
                instance ?: LithoqDatabase(context.applicationContext).also {
                    try {
                        System.loadLibrary("sqlcipher")
                    } catch (_: UnsatisfiedLinkError) {}
                    instance = it
                }
            }
        }
    }

    /**
     * Enforces runtime tamper checks and opens a writable encrypted database instance,
     * zeroizing the passphrase from RAM immediately.
     */
    fun openWritableDatabase(context: Context): SQLiteDatabase {
        val isDebuggableApp = runCatching {
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        }.getOrDefault(false)
        try {
            TamperDetector.assertPristineForDatabaseMount(
                isDebuggableApp = isDebuggableApp,
                context = context
            )
        } catch (sec: SecurityException) {
            runCatching { close() }
            throw sec
        }

        return UnifiedDatabaseKeyManager.withPassphrase(context) { passphrase ->
            val dbFile = context.getDatabasePath(DATABASE_NAME)
            dbFile.parentFile?.mkdirs()
            val db = try {
                SQLiteDatabase.openOrCreateDatabase(dbFile, passphrase, null, null, DATABASE_HOOK)
            } catch (e: DatabaseAuthRequiredException) {
                throw e
            } catch (e: Exception) {
                // Anti-Forensic Defense: If opening fails due to corruption or tampering, auto-reset database
                if (dbFile.exists() && dbFile.length() > 0) {
                    UnifiedDatabaseKeyManager.autoResetDatabase(context.filesDir, "SQLCipher open failed: ${e.message}")
                }
                throw e
            }
            if (db.version == 0) {
                db.beginTransaction()
                try {
                    onCreate(db)
                    db.version = DATABASE_VERSION
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            } else if (db.version < DATABASE_VERSION) {
                db.beginTransaction()
                try {
                    onUpgrade(db, db.version, DATABASE_VERSION)
                    db.version = DATABASE_VERSION
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            db
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        // 1. Account Credentials Table
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS accounts (
                account_id TEXT PRIMARY KEY NOT NULL,
                username TEXT NOT NULL UNIQUE,
                display_name TEXT NOT NULL,
                recovery_email TEXT,
                master_recovery_public_key BLOB NOT NULL,
                argon2_pin_salt BLOB NOT NULL,
                created_at INTEGER NOT NULL,
                is_panic_locked INTEGER NOT NULL DEFAULT 0
            );
            """.trimIndent()
        )

        // 2. Long-term Device Identity Keys (Curve25519 + ML-KEM-1024)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS identity_keys (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                ed25519_public_key BLOB NOT NULL,
                ed25519_private_key BLOB NOT NULL,
                kyber_public_key BLOB NOT NULL,
                kyber_private_key BLOB NOT NULL,
                created_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        // 3. Quantum Pre-Keys Table (Active Signed Prekeys & 100 OTPKs)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS prekeys (
                key_id INTEGER NOT NULL,
                key_type TEXT NOT NULL,
                curve25519_public_key BLOB NOT NULL,
                curve25519_private_key BLOB NOT NULL,
                kyber_public_key BLOB NOT NULL,
                kyber_private_key BLOB NOT NULL,
                signature BLOB,
                is_consumed INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                PRIMARY KEY (key_id, key_type)
            );
            """.trimIndent()
        )

        // 4. Merkle Key Transparency State (RFC 6962 Audited Tree Head)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transparency_audits (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                tree_size INTEGER NOT NULL,
                root_hash BLOB NOT NULL,
                last_audit_timestamp INTEGER NOT NULL,
                consistency_verified INTEGER NOT NULL DEFAULT 1
            );
            """.trimIndent()
        )
        try { db.execSQL("ALTER TABLE identity_keys ADD COLUMN continuity_signature BLOB;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE identity_keys ADD COLUMN mldsa_public_key BLOB;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE identity_keys ADD COLUMN mldsa_private_key BLOB;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE prekeys ADD COLUMN pqc_signature BLOB;") } catch (_: Exception) {}
        createContinuityAndGossipTables(db)

        // 5. Zero-Knowledge OPRF Blinded Contacts Table (Layer 4 Defense)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS contacts (
                lookup_hash BLOB PRIMARY KEY NOT NULL,
                encrypted_payload BLOB NOT NULL,
                recipient_account_id TEXT,
                safety_number TEXT,
                is_verified INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        // 6. Encrypted Conversations Table
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS conversations (
                conversation_id TEXT PRIMARY KEY NOT NULL,
                peer_account_id TEXT NOT NULL UNIQUE,
                peer_username TEXT NOT NULL,
                peer_display_name TEXT NOT NULL,
                last_message TEXT NOT NULL DEFAULT '',
                last_timestamp INTEGER NOT NULL DEFAULT 0,
                unread_count INTEGER NOT NULL DEFAULT 0,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                is_muted INTEGER NOT NULL DEFAULT 0,
                safety_number TEXT NOT NULL DEFAULT '',
                is_verified INTEGER NOT NULL DEFAULT 1,
                disappearing_seconds INTEGER NOT NULL DEFAULT 0,
                is_confidential INTEGER NOT NULL DEFAULT 0
            );
            """.trimIndent()
        )
        try { db.execSQL("ALTER TABLE conversations ADD COLUMN disappearing_seconds INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE conversations ADD COLUMN is_confidential INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}

        // 7. Encrypted Messages Table
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS messages (
                message_id TEXT PRIMARY KEY NOT NULL,
                conversation_id TEXT NOT NULL,
                sender_account_id TEXT NOT NULL,
                recipient_account_id TEXT NOT NULL,
                content TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'SENT',
                is_outgoing INTEGER NOT NULL DEFAULT 1,
                sequence_number INTEGER NOT NULL DEFAULT 0,
                is_starred INTEGER NOT NULL DEFAULT 0,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                reply_to_id TEXT,
                expires_at INTEGER NOT NULL DEFAULT 0,
                is_confidential INTEGER NOT NULL DEFAULT 0
            );
            """.trimIndent()
        )
        try { db.execSQL("ALTER TABLE messages ADD COLUMN is_starred INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE messages ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE messages ADD COLUMN reply_to_id TEXT;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE messages ADD COLUMN expires_at INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE messages ADD COLUMN is_confidential INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}

        // 8. Blocked Users Table (Hardware Enforced Sovereign Blocklist)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS blocked_users (
                account_id TEXT PRIMARY KEY NOT NULL,
                display_name TEXT,
                username TEXT,
                blocked_at INTEGER NOT NULL
            );
            """.trimIndent()
        )
        try { db.execSQL("ALTER TABLE blocked_users ADD COLUMN display_name TEXT;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE blocked_users ADD COLUMN username TEXT;") } catch (_: Exception) {}

        // 8B. Post-Quantum Double Ratchet Sessions Table (Serialized Snapshot Persistence)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ratchet_sessions (
                peer_account_id TEXT PRIMARY KEY NOT NULL,
                peer_device_id TEXT NOT NULL,
                serialized_snapshot BLOB NOT NULL,
                updated_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        // 9. Sovereign Group Policies Table (RFC 9420 MLS Policy Enforcement)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_policies (
                group_id TEXT PRIMARY KEY NOT NULL,
                add_member_role TEXT NOT NULL DEFAULT 'ALL',
                require_admin_approval INTEGER NOT NULL DEFAULT 1,
                send_messages_role TEXT NOT NULL DEFAULT 'ALL',
                send_history_role TEXT NOT NULL DEFAULT 'ADMINS',
                edit_settings_role TEXT NOT NULL DEFAULT 'ADMINS',
                is_confidential INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        // 10. Sovereign Group Members Table (Roster & Role Persistence)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_members (
                group_id TEXT NOT NULL,
                account_id TEXT NOT NULL,
                display_name TEXT NOT NULL,
                username TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT 'MEMBER',
                initials TEXT NOT NULL DEFAULT '',
                avatar_bg INTEGER NOT NULL DEFAULT 0,
                avatar_color INTEGER NOT NULL DEFAULT 0,
                joined_at INTEGER NOT NULL,
                PRIMARY KEY (group_id, account_id)
            );
            """.trimIndent()
        )

        // 11. Dedicated Group Metadata Table (Sovereign TreeKEM MLS Groups)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS groups (
                group_id TEXT PRIMARY KEY NOT NULL,
                group_name TEXT NOT NULL,
                group_description TEXT NOT NULL DEFAULT '',
                group_avatar_uri TEXT,
                creator_account_id TEXT NOT NULL,
                current_epoch INTEGER NOT NULL DEFAULT 0,
                tree_kem_root_fingerprint TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                is_archived INTEGER NOT NULL DEFAULT 0
            );
            """.trimIndent()
        )

        // 12. Group TreeKEM MLS Epoch Cryptographic State
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_treekem_epochs (
                group_id TEXT PRIMARY KEY NOT NULL,
                epoch INTEGER NOT NULL DEFAULT 0,
                message_counter INTEGER NOT NULL DEFAULT 0,
                group_rendezvous_seed BLOB NOT NULL,
                tree_snapshot BLOB NOT NULL,
                confirmation_tag BLOB NOT NULL,
                updated_at INTEGER NOT NULL
            );
            """.trimIndent()
        )

        // 13. Per-Member Group Message Delivery and Read Receipts
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_message_receipts (
                message_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                member_account_id TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'DELIVERED',
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (message_id, member_account_id)
            );
            """.trimIndent()
        )

        try { db.execSQL("ALTER TABLE messages ADD COLUMN sender_display_name TEXT;") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE messages ADD COLUMN message_type TEXT NOT NULL DEFAULT 'TEXT';") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE messages ADD COLUMN sender_username TEXT;") } catch (_: Exception) {}

        // Index on OTPK unconsumed keys for O(1) popping
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_prekeys_unconsumed ON prekeys (key_type, is_consumed);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_conversation ON messages (conversation_id, timestamp);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_conversations_recent ON conversations (is_pinned, last_timestamp);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_group_members_group ON group_members (group_id);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_groups_active ON groups (is_archived, updated_at);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_group_receipts_msg ON group_message_receipts (message_id);")
        applyAvatarAndTrustSchemaV8(db)
        applyCallLogsSchemaV11(db)
        applyCallWakeupTokensSchemaV12(db)
        applyConfidentialChatSchemaV13(db)
        applyMessageRemindersSchemaV15(db)
        applyScheduledMessagesSchemaV16(db)
        applyPollsSchemaV17(db)
        applyMentionsSchemaV18(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS conversations (
                    conversation_id TEXT PRIMARY KEY NOT NULL,
                    peer_account_id TEXT NOT NULL UNIQUE,
                    peer_username TEXT NOT NULL,
                    peer_display_name TEXT NOT NULL,
                    last_message TEXT NOT NULL DEFAULT '',
                    last_timestamp INTEGER NOT NULL DEFAULT 0,
                    unread_count INTEGER NOT NULL DEFAULT 0,
                    is_pinned INTEGER NOT NULL DEFAULT 0,
                    is_muted INTEGER NOT NULL DEFAULT 0,
                    safety_number TEXT NOT NULL DEFAULT '',
                    is_verified INTEGER NOT NULL DEFAULT 1
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS messages (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    conversation_id TEXT NOT NULL,
                    sender_account_id TEXT NOT NULL,
                    recipient_account_id TEXT NOT NULL,
                    content TEXT NOT NULL,
                    timestamp INTEGER NOT NULL,
                    status TEXT NOT NULL DEFAULT 'SENT',
                    is_outgoing INTEGER NOT NULL DEFAULT 1,
                    sequence_number INTEGER NOT NULL DEFAULT 0,
                    is_starred INTEGER NOT NULL DEFAULT 0,
                    is_pinned INTEGER NOT NULL DEFAULT 0,
                    reply_to_id TEXT
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS ratchet_sessions (
                    peer_account_id TEXT PRIMARY KEY NOT NULL,
                    peer_device_id TEXT NOT NULL,
                    serialized_snapshot BLOB NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_conversation ON messages (conversation_id, timestamp);")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_conversations_recent ON conversations (is_pinned, last_timestamp);")
        }
        if (oldVersion < 3) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS group_policies (
                    group_id TEXT PRIMARY KEY NOT NULL,
                    add_member_role TEXT NOT NULL DEFAULT 'ALL',
                    require_admin_approval INTEGER NOT NULL DEFAULT 1,
                    send_messages_role TEXT NOT NULL DEFAULT 'ALL',
                    send_history_role TEXT NOT NULL DEFAULT 'ADMINS',
                    edit_settings_role TEXT NOT NULL DEFAULT 'ADMINS',
                    updated_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS group_members (
                    group_id TEXT NOT NULL,
                    account_id TEXT NOT NULL,
                    display_name TEXT NOT NULL,
                    username TEXT NOT NULL,
                    role TEXT NOT NULL DEFAULT 'MEMBER',
                    initials TEXT NOT NULL DEFAULT '',
                    avatar_bg INTEGER NOT NULL DEFAULT 0,
                    avatar_color INTEGER NOT NULL DEFAULT 0,
                    joined_at INTEGER NOT NULL,
                    PRIMARY KEY (group_id, account_id)
                );
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_group_members_group ON group_members (group_id);")
        }
        if (oldVersion < 4) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS groups (
                    group_id TEXT PRIMARY KEY NOT NULL,
                    group_name TEXT NOT NULL,
                    group_description TEXT NOT NULL DEFAULT '',
                    group_avatar_uri TEXT,
                    creator_account_id TEXT NOT NULL,
                    current_epoch INTEGER NOT NULL DEFAULT 0,
                    tree_kem_root_fingerprint TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    is_archived INTEGER NOT NULL DEFAULT 0
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS group_treekem_epochs (
                    group_id TEXT PRIMARY KEY NOT NULL,
                    epoch INTEGER NOT NULL DEFAULT 0,
                    message_counter INTEGER NOT NULL DEFAULT 0,
                    group_rendezvous_seed BLOB NOT NULL,
                    tree_snapshot BLOB NOT NULL,
                    confirmation_tag BLOB NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS group_message_receipts (
                    message_id TEXT NOT NULL,
                    group_id TEXT NOT NULL,
                    member_account_id TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'DELIVERED',
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (message_id, member_account_id)
                );
                """.trimIndent()
            )
            try { db.execSQL("ALTER TABLE messages ADD COLUMN sender_display_name TEXT;") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE messages ADD COLUMN message_type TEXT NOT NULL DEFAULT 'TEXT';") } catch (_: Exception) {}
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_groups_active ON groups (is_archived, updated_at);")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_group_receipts_msg ON group_message_receipts (message_id);")
        }
        if (oldVersion < 5) {
            try { db.execSQL("ALTER TABLE messages ADD COLUMN expires_at INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE conversations ADD COLUMN disappearing_seconds INTEGER NOT NULL DEFAULT 0;") } catch (_: Exception) {}
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS blocked_users (
                    account_id TEXT PRIMARY KEY NOT NULL,
                    blocked_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
        }
        if (oldVersion < 6) {
            try { db.execSQL("ALTER TABLE identity_keys ADD COLUMN continuity_signature BLOB;") } catch (_: Exception) {}
            createContinuityAndGossipTables(db)
        }
        if (oldVersion < 7) {
            try { db.execSQL("ALTER TABLE identity_keys ADD COLUMN mldsa_public_key BLOB;") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE identity_keys ADD COLUMN mldsa_private_key BLOB;") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE prekeys ADD COLUMN pqc_signature BLOB;") } catch (_: Exception) {}
        }
        if (oldVersion < 8) {
            applyAvatarAndTrustSchemaV8(db)
        }
        if (oldVersion < 9) {
            try { db.execSQL("ALTER TABLE blocked_users ADD COLUMN display_name TEXT;") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE blocked_users ADD COLUMN username TEXT;") } catch (_: Exception) {}
        }
        if (oldVersion < 10) {
            try { db.execSQL("ALTER TABLE messages ADD COLUMN sender_username TEXT;") } catch (_: Exception) {}
        }
        if (oldVersion < 11) {
            applyCallLogsSchemaV11(db)
        }
        if (oldVersion < 12) {
            applyCallWakeupTokensSchemaV12(db)
        }
        if (oldVersion < 13) {
            applyConfidentialChatSchemaV13(db)
        }
        if (oldVersion < 14) {
            try { db.execSQL("ALTER TABLE peer_call_wakeup_tokens ADD COLUMN pq_call_push_key BLOB;") } catch (_: Exception) {}
        }
        if (oldVersion < 15) {
            applyMessageRemindersSchemaV15(db)
        }
        if (oldVersion < 16) {
            applyScheduledMessagesSchemaV16(db)
        }
        if (oldVersion < 17) {
            applyPollsSchemaV17(db)
        }
        if (oldVersion < 18) {
            applyMentionsSchemaV18(db)
        }
    }

    private fun applyMentionsSchemaV18(db: SQLiteDatabase) {
        try {
            db.execSQL("ALTER TABLE messages ADD COLUMN mentions_me INTEGER NOT NULL DEFAULT 0;")
        } catch (_: Exception) {}
        try {
            db.execSQL("ALTER TABLE conversations ADD COLUMN unread_mention_count INTEGER NOT NULL DEFAULT 0;")
        } catch (_: Exception) {}
        try {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_messages_unread_mentions " +
                    "ON messages (conversation_id, mentions_me, is_outgoing, status, timestamp);"
            )
        } catch (_: Exception) {}
    }

    private fun applyMessageRemindersSchemaV15(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_reminders (
                reminder_id TEXT PRIMARY KEY NOT NULL,
                message_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                repeat_type TEXT NOT NULL DEFAULT 'ONCE',
                interval_hours INTEGER NOT NULL DEFAULT 1,
                trigger_hour INTEGER NOT NULL DEFAULT 9,
                trigger_minute INTEGER NOT NULL DEFAULT 0,
                weekdays_mask INTEGER NOT NULL DEFAULT 0,
                next_trigger_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER NOT NULL DEFAULT 0,
                is_confidential INTEGER NOT NULL DEFAULT 0,
                is_enabled INTEGER NOT NULL DEFAULT 1,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_message_reminders_msg_unique ON message_reminders (message_id);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_message_reminders_due ON message_reminders (is_enabled, next_trigger_at_ms);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_message_reminders_conv ON message_reminders (conversation_id);")
    }

    private fun applyScheduledMessagesSchemaV16(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS scheduled_messages (
                schedule_id TEXT PRIMARY KEY NOT NULL,
                conversation_id TEXT NOT NULL,
                peer_account_id TEXT NOT NULL,
                content TEXT NOT NULL,
                repeat_type TEXT NOT NULL DEFAULT 'ONCE',
                weekdays_mask INTEGER NOT NULL DEFAULT 0,
                day_of_month INTEGER NOT NULL DEFAULT 1,
                trigger_hour INTEGER NOT NULL DEFAULT 9,
                trigger_minute INTEGER NOT NULL DEFAULT 0,
                zone_id TEXT NOT NULL,
                end_rule TEXT NOT NULL DEFAULT 'NEVER',
                end_date_ms INTEGER NOT NULL DEFAULT 0,
                max_count INTEGER NOT NULL DEFAULT 0,
                sent_count INTEGER NOT NULL DEFAULT 0,
                next_trigger_at_ms INTEGER NOT NULL,
                last_sent_occurrence_ms INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'ACTIVE',
                last_result TEXT NOT NULL DEFAULT 'Pending',
                is_confidential INTEGER NOT NULL DEFAULT 0,
                is_group INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_scheduled_messages_due ON scheduled_messages (status, next_trigger_at_ms);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_scheduled_messages_conv ON scheduled_messages (conversation_id, status, next_trigger_at_ms);")
    }

    private fun applyPollsSchemaV17(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS polls (
                poll_id TEXT PRIMARY KEY NOT NULL,
                message_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                creator_account_id TEXT NOT NULL,
                creator_role_snapshot TEXT NOT NULL DEFAULT 'MEMBER',
                mode TEXT NOT NULL DEFAULT 'CHOICE',
                choice_cap INTEGER NOT NULL DEFAULT 1,
                question TEXT NOT NULL,
                visibility_rule TEXT NOT NULL DEFAULT 'OWNER_AND_ADMINS',
                shield_mode TEXT NOT NULL DEFAULT 'NONE',
                close_rule TEXT NOT NULL DEFAULT 'MANUAL',
                close_at_ms INTEGER NOT NULL DEFAULT 0,
                quorum_target INTEGER NOT NULL DEFAULT 0,
                eligibility TEXT NOT NULL DEFAULT 'ALL',
                snapshot_member_ids_json TEXT NOT NULL DEFAULT '[]',
                allow_change INTEGER NOT NULL DEFAULT 1,
                allow_suggest_options INTEGER NOT NULL DEFAULT 0,
                auto_pin INTEGER NOT NULL DEFAULT 0,
                verified_only INTEGER NOT NULL DEFAULT 0,
                redact_preview INTEGER NOT NULL DEFAULT 0,
                shuffle_options INTEGER NOT NULL DEFAULT 0,
                allow_note INTEGER NOT NULL DEFAULT 1,
                is_closed INTEGER NOT NULL DEFAULT 0,
                closed_by_account_id TEXT,
                closed_at_ms INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS poll_options (
                poll_id TEXT NOT NULL,
                option_id TEXT NOT NULL,
                option_index INTEGER NOT NULL,
                label TEXT NOT NULL,
                added_by_account_id TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL,
                PRIMARY KEY (poll_id, option_id)
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS poll_votes (
                poll_id TEXT NOT NULL,
                voter_account_id TEXT NOT NULL,
                selected_option_ids_json TEXT NOT NULL,
                note TEXT NOT NULL DEFAULT '',
                vote_seq INTEGER NOT NULL DEFAULT 1,
                updated_at_ms INTEGER NOT NULL,
                sync_status TEXT NOT NULL DEFAULT 'SYNCED',
                PRIMARY KEY (poll_id, voter_account_id)
            );
            """.trimIndent()
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_polls_msg_unique ON polls (message_id);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_polls_conv ON polls (conversation_id, created_at_ms);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_polls_autoclose ON polls (is_closed, close_at_ms);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_poll_options_order ON poll_options (poll_id, option_index);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_poll_votes_pending ON poll_votes (sync_status, updated_at_ms);")
    }

    private fun applyConfidentialChatSchemaV13(db: SQLiteDatabase) {
        val statements = listOf(
            "ALTER TABLE conversations ADD COLUMN is_confidential INTEGER NOT NULL DEFAULT 0;",
            "ALTER TABLE messages ADD COLUMN is_confidential INTEGER NOT NULL DEFAULT 0;",
            "ALTER TABLE group_policies ADD COLUMN is_confidential INTEGER NOT NULL DEFAULT 0;"
        )
        for (sql in statements) {
            try {
                db.execSQL(sql)
            } catch (_: Exception) {}
        }
    }

    private fun applyCallWakeupTokensSchemaV12(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS peer_call_wakeup_tokens (
                peer_account_id TEXT NOT NULL,
                device_tag TEXT NOT NULL,
                wakeup_token TEXT NOT NULL,
                issued_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                pq_call_push_key BLOB,
                PRIMARY KEY (peer_account_id, device_tag)
            );
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_peer_call_wakeup_peer ON peer_call_wakeup_tokens (peer_account_id, updated_at DESC);")
    }

    private fun applyCallLogsSchemaV11(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS call_logs (
                call_id TEXT PRIMARY KEY NOT NULL,
                peer_key TEXT NOT NULL,
                peer_account_id TEXT,
                peer_display_name TEXT NOT NULL,
                peer_username TEXT,
                direction TEXT NOT NULL,
                is_video INTEGER NOT NULL DEFAULT 0,
                outcome TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                connected_at INTEGER,
                ended_at INTEGER NOT NULL,
                duration_seconds INTEGER NOT NULL DEFAULT 0
            );
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_call_logs_started ON call_logs (started_at DESC);")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_call_logs_peer ON call_logs (peer_key, started_at DESC);")
    }

    private fun applyAvatarAndTrustSchemaV8(db: SQLiteDatabase) {
        val statements = listOf(
            // Self account encrypted avatar state & rotation policy
            "ALTER TABLE accounts ADD COLUMN avatar_blob_id TEXT;",
            "ALTER TABLE accounts ADD COLUMN avatar_version INTEGER NOT NULL DEFAULT 0;",
            "ALTER TABLE accounts ADD COLUMN avatar_visibility TEXT NOT NULL DEFAULT 'CONTACTS_ONLY';",
            "ALTER TABLE accounts ADD COLUMN avatar_root_key BLOB;",
            "ALTER TABLE accounts ADD COLUMN avatar_shred_token TEXT;",
            "ALTER TABLE accounts ADD COLUMN avatar_local_path TEXT;",
            "ALTER TABLE accounts ADD COLUMN avatar_rotate_days INTEGER NOT NULL DEFAULT 0;",
            "ALTER TABLE accounts ADD COLUMN avatar_next_rotation_at INTEGER NOT NULL DEFAULT 0;",
            // Contact conversation E2EE avatar state
            "ALTER TABLE conversations ADD COLUMN peer_avatar_blob_id TEXT;",
            "ALTER TABLE conversations ADD COLUMN peer_avatar_version INTEGER NOT NULL DEFAULT 0;",
            "ALTER TABLE conversations ADD COLUMN peer_avatar_root_key BLOB;",
            "ALTER TABLE conversations ADD COLUMN peer_avatar_local_path TEXT;",
            "ALTER TABLE conversations ADD COLUMN peer_avatar_sha256 TEXT;",
            // Group E2EE avatar state & TreeKEM-linked rotation
            "ALTER TABLE groups ADD COLUMN group_avatar_blob_id TEXT;",
            "ALTER TABLE groups ADD COLUMN group_avatar_version INTEGER NOT NULL DEFAULT 0;",
            "ALTER TABLE groups ADD COLUMN group_avatar_root_key BLOB;",
            "ALTER TABLE groups ADD COLUMN group_avatar_shred_token TEXT;",
            "ALTER TABLE groups ADD COLUMN group_avatar_sha256 TEXT;",
            "ALTER TABLE groups ADD COLUMN group_avatar_rotate_days INTEGER NOT NULL DEFAULT 0;",
            "ALTER TABLE groups ADD COLUMN group_avatar_next_rotation_at INTEGER NOT NULL DEFAULT 0;",
            // Pin per-device ML-DSA-44 verification key for signed avatar descriptors
            "ALTER TABLE peer_identity_trust ADD COLUMN pqc_identity_key_public BLOB;"
        )
        for (sql in statements) {
            try {
                db.execSQL(sql)
            } catch (_: Exception) {}
        }
    }

    private fun createContinuityAndGossipTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS kt_gossip_history (
                tree_size INTEGER PRIMARY KEY NOT NULL,
                epoch_id INTEGER NOT NULL DEFAULT 0,
                root_hash BLOB NOT NULL,
                source TEXT NOT NULL,
                equivocation_detected INTEGER NOT NULL DEFAULT 0,
                alert_message TEXT,
                observed_at INTEGER NOT NULL
            );
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS peer_identity_trust (
                peer_account_id TEXT PRIMARY KEY NOT NULL,
                peer_device_id TEXT,
                identity_key_public BLOB NOT NULL,
                kyber_identity_key_public BLOB NOT NULL,
                master_recovery_public_key BLOB,
                continuity_verified INTEGER NOT NULL DEFAULT 0,
                key_changed_unverified INTEGER NOT NULL DEFAULT 0,
                continuity_notice TEXT,
                updated_at INTEGER NOT NULL
            );
            """.trimIndent()
        )
    }
}
