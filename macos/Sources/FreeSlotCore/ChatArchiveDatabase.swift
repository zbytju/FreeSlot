import Foundation
import SQLite3

private let SQLITE_TRANSIENT = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

public struct GroupChatSummaryInfo: Equatable {
    public let name: String
    public let count: Int
    public let latest: Date

    public init(name: String, count: Int, latest: Date) {
        self.name = name
        self.count = count
        self.latest = latest
    }
}

/// Unlimited local SQLite archive (WAL mode, 0600 permissions) storing EVERY captured WeChat message
/// and EVERY AI group summary with zero row-count limit and zero expiration pruning.
public final class ChatArchiveDatabase {
    public static let shared = ChatArchiveDatabase()

    public let dbURL: URL
    private var db: OpaquePointer?
    private let lock = NSLock()

    public init(dbURL: URL? = nil, legacyJSONURL: URL? = nil) {
        let appDir: URL
        if let custom = dbURL {
            self.dbURL = custom
            appDir = custom.deletingLastPathComponent()
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            appDir = appSupport.appendingPathComponent("FreeSlot", isDirectory: true)
            self.dbURL = appDir.appendingPathComponent("chat_archive.sqlite")
        }
        try? FileManager.default.createDirectory(at: appDir, withIntermediateDirectories: true)
        openAndInitSchema()

        let jsonToMigrate = legacyJSONURL ?? (dbURL == nil ? appDir.appendingPathComponent("chat_archive.json") : nil)
        if let legacy = jsonToMigrate {
            migrateLegacyJSONIfPresent(legacy)
        }
    }

    deinit {
        lock.lock()
        if let db { sqlite3_close(db) }
        db = nil
        lock.unlock()
    }

    private func openAndInitSchema() {
        lock.lock()
        defer { lock.unlock() }

        var handle: OpaquePointer?
        let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX
        guard sqlite3_open_v2(dbURL.path, &handle, flags, nil) == SQLITE_OK, let handle else {
            if let handle { sqlite3_close(handle) }
            return
        }
        self.db = handle
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: dbURL.path)
        sqlite3_busy_timeout(handle, 2000)

        let schema = """
        PRAGMA journal_mode=WAL;
        PRAGMA synchronous=NORMAL;
        CREATE TABLE IF NOT EXISTS messages (
            id TEXT PRIMARY KEY,
            sender TEXT NOT NULL,
            sender_lower TEXT NOT NULL,
            text TEXT NOT NULL,
            ts REAL NOT NULL,
            source_channel TEXT NOT NULL,
            usernoted_row_id INTEGER
        );
        CREATE INDEX IF NOT EXISTS idx_messages_sender_ts ON messages(sender_lower, ts);
        CREATE INDEX IF NOT EXISTS idx_messages_ts ON messages(ts);
        CREATE UNIQUE INDEX IF NOT EXISTS idx_messages_usernoted_row
            ON messages(usernoted_row_id) WHERE usernoted_row_id IS NOT NULL;

        CREATE TABLE IF NOT EXISTS summaries (
            id TEXT PRIMARY KEY,
            group_name TEXT NOT NULL,
            start_ts REAL NOT NULL,
            end_ts REAL NOT NULL,
            message_count INTEGER NOT NULL,
            summary_md TEXT NOT NULL,
            source_transcript TEXT NOT NULL,
            created_ts REAL NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_summaries_created ON summaries(created_ts DESC);
        """
        _ = sqlite3_exec(handle, schema, nil, nil, nil)
    }

    private func migrateLegacyJSONIfPresent(_ jsonURL: URL) {
        guard FileManager.default.fileExists(atPath: jsonURL.path),
              let data = try? Data(contentsOf: jsonURL) else { return }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        guard let legacy = try? decoder.decode(PersistedChatArchive.self, from: data) else { return }
        if !legacy.messages.isEmpty {
            _ = bulkUpsertMessages(legacy.messages)
        }
        for s in legacy.summaries {
            saveSummary(s)
        }
        let backup = jsonURL.appendingPathExtension("migrated.bak")
        try? FileManager.default.removeItem(at: backup)
        try? FileManager.default.moveItem(at: jsonURL, to: backup)
    }

    @discardableResult
    public func upsertMessage(_ msg: ArchivedChatMessage) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return upsertMessageLocked(msg)
    }

    @discardableResult
    public func bulkUpsertMessages(_ messages: [ArchivedChatMessage]) -> Int {
        guard !messages.isEmpty else { return 0 }
        lock.lock()
        defer { lock.unlock() }
        guard let db else { return 0 }

        var inserted = 0
        _ = sqlite3_exec(db, "BEGIN IMMEDIATE;", nil, nil, nil)
        for m in messages {
            if upsertMessageLocked(m) {
                inserted += 1
            }
        }
        _ = sqlite3_exec(db, "COMMIT;", nil, nil, nil)
        return inserted
    }

    private func upsertMessageLocked(_ msg: ArchivedChatMessage) -> Bool {
        guard let db else { return false }
        let cleanSender = msg.sender.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanText = msg.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanSender.isEmpty, !cleanText.isEmpty else { return false }
        let senderLower = cleanSender.lowercased()
        let ts = msg.timestamp.timeIntervalSince1970

        // 1. Exact match by usernoted_row_id (update text if full-text OCR provided longer content)
        if let rid = msg.usernotedRowId {
            var qStmt: OpaquePointer?
            if sqlite3_prepare_v2(db, "SELECT id, text FROM messages WHERE usernoted_row_id = ? LIMIT 1;", -1, &qStmt, nil) == SQLITE_OK, let qStmt {
                defer { sqlite3_finalize(qStmt) }
                sqlite3_bind_int64(qStmt, 1, rid)
                if sqlite3_step(qStmt) == SQLITE_ROW {
                    let existingId = columnString(qStmt, 0)
                    let existingText = columnString(qStmt, 1)
                    if cleanText.count > existingText.count {
                        updateMessageTextLocked(id: existingId, newText: cleanText)
                    }
                    return false
                }
            }
        }

        // 2. Near-time cross-channel dedup (same sender within +/- 45s & same leading prefix; prefer longer text)
        var nearStmt: OpaquePointer?
        let nearSQL = """
        SELECT id, text, usernoted_row_id
        FROM messages
        WHERE sender_lower = ? AND ts >= ? AND ts <= ?
        ORDER BY ts DESC
        LIMIT 12;
        """
        if sqlite3_prepare_v2(db, nearSQL, -1, &nearStmt, nil) == SQLITE_OK, let nearStmt {
            defer { sqlite3_finalize(nearStmt) }
            sqlite3_bind_text(nearStmt, 1, senderLower, -1, SQLITE_TRANSIENT)
            sqlite3_bind_double(nearStmt, 2, ts - 45.0)
            sqlite3_bind_double(nearStmt, 3, ts + 45.0)
            let newPrefix = String(cleanText.prefix(32))
            while sqlite3_step(nearStmt) == SQLITE_ROW {
                let existingId = columnString(nearStmt, 0)
                let existingText = columnString(nearStmt, 1)
                let existingPrefix = String(existingText.prefix(32))
                if existingText.hasPrefix(newPrefix) || cleanText.hasPrefix(existingPrefix) {
                    if cleanText.count > existingText.count {
                        updateMessageTextLocked(id: existingId, newText: cleanText)
                    }
                    if let rid = msg.usernotedRowId, sqlite3_column_type(nearStmt, 2) == SQLITE_NULL {
                        attachRowIdLocked(id: existingId, rowId: rid)
                    }
                    return false
                }
            }
        }

        // 3. Insert new permanent record
        let insSQL = """
        INSERT OR IGNORE INTO messages (id, sender, sender_lower, text, ts, source_channel, usernoted_row_id)
        VALUES (?, ?, ?, ?, ?, ?, ?);
        """
        var insStmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, insSQL, -1, &insStmt, nil) == SQLITE_OK, let insStmt else { return false }
        defer { sqlite3_finalize(insStmt) }

        sqlite3_bind_text(insStmt, 1, msg.id, -1, SQLITE_TRANSIENT)
        sqlite3_bind_text(insStmt, 2, cleanSender, -1, SQLITE_TRANSIENT)
        sqlite3_bind_text(insStmt, 3, senderLower, -1, SQLITE_TRANSIENT)
        sqlite3_bind_text(insStmt, 4, cleanText, -1, SQLITE_TRANSIENT)
        sqlite3_bind_double(insStmt, 5, ts)
        sqlite3_bind_text(insStmt, 6, msg.sourceChannel, -1, SQLITE_TRANSIENT)
        if let rid = msg.usernotedRowId {
            sqlite3_bind_int64(insStmt, 7, rid)
        } else {
            sqlite3_bind_null(insStmt, 7)
        }

        return sqlite3_step(insStmt) == SQLITE_DONE && sqlite3_changes(db) > 0
    }

    private func updateMessageTextLocked(id: String, newText: String) {
        guard let db else { return }
        var stmt: OpaquePointer?
        if sqlite3_prepare_v2(db, "UPDATE messages SET text = ? WHERE id = ?;", -1, &stmt, nil) == SQLITE_OK, let stmt {
            defer { sqlite3_finalize(stmt) }
            sqlite3_bind_text(stmt, 1, newText, -1, SQLITE_TRANSIENT)
            sqlite3_bind_text(stmt, 2, id, -1, SQLITE_TRANSIENT)
            _ = sqlite3_step(stmt)
        }
    }

    private func attachRowIdLocked(id: String, rowId: Int64) {
        guard let db else { return }
        var stmt: OpaquePointer?
        if sqlite3_prepare_v2(db, "UPDATE OR IGNORE messages SET usernoted_row_id = ? WHERE id = ?;", -1, &stmt, nil) == SQLITE_OK, let stmt {
            defer { sqlite3_finalize(stmt) }
            sqlite3_bind_int64(stmt, 1, rowId)
            sqlite3_bind_text(stmt, 2, id, -1, SQLITE_TRANSIENT)
            _ = sqlite3_step(stmt)
        }
    }

    public func totalMessageCount() -> Int {
        lock.lock()
        defer { lock.unlock() }
        guard let db else { return 0 }
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, "SELECT COUNT(*) FROM messages;", -1, &stmt, nil) == SQLITE_OK, let stmt else { return 0 }
        defer { sqlite3_finalize(stmt) }
        return sqlite3_step(stmt) == SQLITE_ROW ? Int(sqlite3_column_int64(stmt, 0)) : 0
    }

    public func knownGroups() -> [GroupChatSummaryInfo] {
        lock.lock()
        defer { lock.unlock() }
        guard let db else { return [] }
        let sql = """
        SELECT MAX(sender), COUNT(*), MAX(ts)
        FROM messages
        WHERE sender_lower NOT IN ('', '微信通知', '微信消息')
        GROUP BY sender_lower
        ORDER BY MAX(ts) DESC;
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }

        var out: [GroupChatSummaryInfo] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let name = columnString(stmt, 0)
            let cnt = Int(sqlite3_column_int64(stmt, 1))
            let latestTs = sqlite3_column_double(stmt, 2)
            out.append(GroupChatSummaryInfo(name: name, count: cnt, latest: Date(timeIntervalSince1970: latestTs)))
        }
        return out
    }

    public func queryMessages(groupQuery: String, start: Date, end: Date) -> [ArchivedChatMessage] {
        lock.lock()
        defer { lock.unlock() }
        guard let db else { return [] }

        let lo = min(start, end).timeIntervalSince1970
        let hi = max(start, end).timeIntervalSince1970
        let q = groupQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()

        if q.isEmpty {
            return runMessageQueryLocked(
                sql: "SELECT id, sender, text, ts, source_channel, usernoted_row_id FROM messages WHERE ts >= ? AND ts <= ? ORDER BY ts ASC;",
                bind: { stmt in
                    sqlite3_bind_double(stmt, 1, lo)
                    sqlite3_bind_double(stmt, 2, hi)
                }
            )
        }

        // Exact sender match first; fall back to substring match if user typed a keyword
        let exact = runMessageQueryLocked(
            sql: "SELECT id, sender, text, ts, source_channel, usernoted_row_id FROM messages WHERE sender_lower = ? AND ts >= ? AND ts <= ? ORDER BY ts ASC;",
            bind: { stmt in
                sqlite3_bind_text(stmt, 1, q, -1, SQLITE_TRANSIENT)
                sqlite3_bind_double(stmt, 2, lo)
                sqlite3_bind_double(stmt, 3, hi)
            }
        )
        if !exact.isEmpty { return exact }

        let likePattern = "%\(q)%"
        return runMessageQueryLocked(
            sql: "SELECT id, sender, text, ts, source_channel, usernoted_row_id FROM messages WHERE sender_lower LIKE ? AND ts >= ? AND ts <= ? ORDER BY ts ASC;",
            bind: { stmt in
                sqlite3_bind_text(stmt, 1, likePattern, -1, SQLITE_TRANSIENT)
                sqlite3_bind_double(stmt, 2, lo)
                sqlite3_bind_double(stmt, 3, hi)
            }
        )
    }

    private func runMessageQueryLocked(sql: String, bind: (OpaquePointer) -> Void) -> [ArchivedChatMessage] {
        guard let db else { return [] }
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }
        bind(stmt)

        var out: [ArchivedChatMessage] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let id = columnString(stmt, 0)
            let sender = columnString(stmt, 1)
            let text = columnString(stmt, 2)
            let ts = Date(timeIntervalSince1970: sqlite3_column_double(stmt, 3))
            let ch = columnString(stmt, 4)
            let rid: Int64? = sqlite3_column_type(stmt, 5) == SQLITE_NULL ? nil : sqlite3_column_int64(stmt, 5)
            out.append(ArchivedChatMessage(id: id, sender: sender, text: text, timestamp: ts, sourceChannel: ch, usernotedRowId: rid))
        }
        return out
    }

    // MARK: - Summaries (Unlimited)

    public func saveSummary(_ s: GroupSummaryRecord) {
        lock.lock()
        defer { lock.unlock() }
        guard let db else { return }
        let sql = """
        INSERT OR REPLACE INTO summaries
            (id, group_name, start_ts, end_ts, message_count, summary_md, source_transcript, created_ts)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?);
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return }
        defer { sqlite3_finalize(stmt) }
        sqlite3_bind_text(stmt, 1, s.id, -1, SQLITE_TRANSIENT)
        sqlite3_bind_text(stmt, 2, s.groupName, -1, SQLITE_TRANSIENT)
        sqlite3_bind_double(stmt, 3, s.startTime.timeIntervalSince1970)
        sqlite3_bind_double(stmt, 4, s.endTime.timeIntervalSince1970)
        sqlite3_bind_int64(stmt, 5, Int64(s.messageCount))
        sqlite3_bind_text(stmt, 6, s.summaryMarkdown, -1, SQLITE_TRANSIENT)
        sqlite3_bind_text(stmt, 7, s.sourceTranscript, -1, SQLITE_TRANSIENT)
        sqlite3_bind_double(stmt, 8, s.createdAt.timeIntervalSince1970)
        _ = sqlite3_step(stmt)
    }

    public func listSummaries() -> [GroupSummaryRecord] {
        lock.lock()
        defer { lock.unlock() }
        guard let db else { return [] }
        let sql = """
        SELECT id, group_name, start_ts, end_ts, message_count, summary_md, source_transcript, created_ts
        FROM summaries
        ORDER BY created_ts DESC;
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }
        var out: [GroupSummaryRecord] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            out.append(GroupSummaryRecord(
                id: columnString(stmt, 0),
                groupName: columnString(stmt, 1),
                startTime: Date(timeIntervalSince1970: sqlite3_column_double(stmt, 2)),
                endTime: Date(timeIntervalSince1970: sqlite3_column_double(stmt, 3)),
                messageCount: Int(sqlite3_column_int64(stmt, 4)),
                summaryMarkdown: columnString(stmt, 5),
                sourceTranscript: columnString(stmt, 6),
                createdAt: Date(timeIntervalSince1970: sqlite3_column_double(stmt, 7))
            ))
        }
        return out
    }

    public func deleteSummary(id: String) {
        lock.lock()
        defer { lock.unlock() }
        guard let db else { return }
        var stmt: OpaquePointer?
        if sqlite3_prepare_v2(db, "DELETE FROM summaries WHERE id = ?;", -1, &stmt, nil) == SQLITE_OK, let stmt {
            defer { sqlite3_finalize(stmt) }
            sqlite3_bind_text(stmt, 1, id, -1, SQLITE_TRANSIENT)
            _ = sqlite3_step(stmt)
        }
    }

    private func columnString(_ stmt: OpaquePointer, _ idx: Int32) -> String {
        guard let cStr = sqlite3_column_text(stmt, idx) else { return "" }
        return String(cString: cStr)
    }
}
