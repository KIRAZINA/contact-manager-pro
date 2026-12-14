package com.example.contacts.repository;

import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.enum_.ContactStatus;
import com.example.contacts.domain.value.Address;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ValidationException;

import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;

/**
 * SQLite-backed implementation of {@link ContactRepository}.
 *
 * Improvements over the previous CSV-based approach (see Architectural Review):
 *  - Issue 4.1: ACID transactions replace fragile file-write semantics
 *  - Issue 4.2: Single-row INSERT/UPDATE instead of full O(n) file rewrite
 *  - Issue 4.3: WAL journal mode prevents crash between memory update and flush
 *  - Issue 4.4: Schema enforces structure — malformed "rows" cannot exist
 *  - Issue 5.1/5.2: SQL LIKE search — no token explosion, no in-memory O(n×tokens) scan
 *  - Issue 6.1/6.2: Search logic lives in SQL, not in the domain entity
 *  - Issue 3.1: ReentrantReadWriteLock — concurrent reads no longer block each other
 *  - Issue 3.2: Every read reconstructs a fresh Contact from a ResultSet — no shared
 *               mutable references escape the repository
 */
public final class SqliteContactRepository implements ContactRepository, IdempotencyRepository, AutoCloseable {

    // ---------- Schema ----------
    private static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS contacts (
                id            TEXT PRIMARY KEY,
                first_name    TEXT NOT NULL,
                last_name     TEXT NOT NULL,
                phones        TEXT NOT NULL DEFAULT '',
                emails        TEXT NOT NULL DEFAULT '',
                addr_street   TEXT,
                addr_city     TEXT,
                addr_region   TEXT,
                addr_postal   TEXT,
                addr_country  TEXT,
                created_at    TEXT NOT NULL,
                updated_at    TEXT NOT NULL,
                status        TEXT NOT NULL
            )
            """;

    private static final String UPSERT = """
            INSERT INTO contacts
                (id, first_name, last_name, phones, emails,
                 addr_street, addr_city, addr_region, addr_postal, addr_country,
                 created_at, updated_at, status)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
            ON CONFLICT(id) DO UPDATE SET
                first_name   = excluded.first_name,
                last_name    = excluded.last_name,
                phones       = excluded.phones,
                emails       = excluded.emails,
                addr_street  = excluded.addr_street,
                addr_city    = excluded.addr_city,
                addr_region  = excluded.addr_region,
                addr_postal  = excluded.addr_postal,
                addr_country = excluded.addr_country,
                created_at   = excluded.created_at,
                updated_at   = excluded.updated_at,
                status       = excluded.status
            """;

    private static final String SELECT_ALL  = "SELECT * FROM contacts";
    private static final String CREATE_IDEMPOTENCY_TABLE = """
            CREATE TABLE IF NOT EXISTS idempotency_keys (
                idem_key      TEXT PRIMARY KEY,
                request_hash  TEXT NOT NULL,
                status_code   INTEGER NOT NULL,
                response_body TEXT NOT NULL,
                created_at    TEXT NOT NULL
            )
            """;
    private static final String FIND_IDEMPOTENCY =
            "SELECT * FROM idempotency_keys WHERE idem_key = ?";
    private static final String INSERT_IDEMPOTENCY = """
            INSERT INTO idempotency_keys (idem_key, request_hash, status_code, response_body, created_at)
            VALUES (?,?,?,?,?)
            ON CONFLICT(idem_key) DO NOTHING
            """;
    private static final String CREATE_REVISIONS_TABLE = """
            CREATE TABLE IF NOT EXISTS contact_revisions (
                revision_id   INTEGER PRIMARY KEY AUTOINCREMENT,
                contact_id    TEXT NOT NULL,
                recorded_at   TEXT NOT NULL,
                event_type    TEXT NOT NULL,
                first_name    TEXT,
                last_name     TEXT,
                phones        TEXT,
                emails        TEXT,
                addr_street   TEXT,
                addr_city     TEXT,
                addr_region   TEXT,
                addr_postal   TEXT,
                addr_country  TEXT,
                created_at    TEXT,
                updated_at    TEXT,
                status        TEXT
            )
            """;
    private static final String CREATE_REVISIONS_INDEX = """
            CREATE INDEX IF NOT EXISTS idx_revisions_contact_time
                ON contact_revisions(contact_id, recorded_at, revision_id)
            """;
    private static final String INSERT_REVISION = """
            INSERT INTO contact_revisions
                (contact_id, recorded_at, event_type,
                 first_name, last_name, phones, emails,
                 addr_street, addr_city, addr_region, addr_postal, addr_country,
                 created_at, updated_at, status)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """;
    private static final String FIND_REVISION_ASOF = """
            SELECT * FROM contact_revisions
            WHERE contact_id = ? AND recorded_at <= ?
            ORDER BY recorded_at DESC, revision_id DESC
            LIMIT 1
            """;
    private static final String SELECT_BY_ID = "SELECT * FROM contacts WHERE id = ?";
    private static final String DELETE_BY_ID = "DELETE FROM contacts WHERE id = ?";
    private static final String SEARCH = """
            SELECT * FROM contacts
            WHERE lower(first_name) LIKE ? ESCAPE '\\'
               OR lower(last_name)  LIKE ? ESCAPE '\\'
               OR lower(phones)     LIKE ? ESCAPE '\\'
               OR lower(emails)     LIKE ? ESCAPE '\\'
            """;

    // ---------- State ----------
    private final String jdbcUrl;
    /** Single shared connection — protected by the read/write lock. */
    private Connection connection;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    // ---------- Construction ----------

    public SqliteContactRepository(String dbPath) {
        this.jdbcUrl = "jdbc:sqlite:" + dbPath;
        this.connection = openConnection();
        initSchema();
    }

    private Connection openConnection() {
        try {
            Connection conn = DriverManager.getConnection(jdbcUrl);
            try (Statement st = conn.createStatement()) {
                // WAL mode: no crash between memory update and disk write (Issue 4.3)
                st.execute("PRAGMA journal_mode=WAL");
                // Enforce foreign keys for future schema evolution
                st.execute("PRAGMA foreign_keys=ON");
                // Synchronous=NORMAL is safe with WAL and much faster than FULL
                st.execute("PRAGMA synchronous=NORMAL");
            }
            return conn;
        } catch (SQLException e) {
            throw new RuntimeException("Cannot open SQLite database: " + jdbcUrl, e);
        }
    }

    private void initSchema() {
        lock.writeLock().lock();
        try (Statement st = connection.createStatement()) {
            // Schema versioning via PRAGMA user_version:
            //   v0 = legacy unversioned DB with only `contacts`
            //   v1 = `contacts` table
            //   v2 = + `idempotency_keys` table
            //   v3 = + `contact_revisions` table + index (current)
            // CREATE IF NOT EXISTS makes every upgrade a no-op for tables that
            // already exist, so unversioned DBs upgrade in place without data loss.
            st.execute(CREATE_TABLE);
            st.execute(CREATE_IDEMPOTENCY_TABLE);
            st.execute(CREATE_REVISIONS_TABLE);
            st.execute(CREATE_REVISIONS_INDEX);
            int version = 0;
            try (ResultSet rs = st.executeQuery("PRAGMA user_version")) {
                if (rs.next()) {
                    version = rs.getInt(1);
                }
            }
            if (version < 3) {
                st.execute("PRAGMA user_version = 3");
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to initialise SQLite schema", e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    // ---------- IdempotencyRepository implementation ----------

    @Override
    public Optional<IdempotencyRecord> findIdempotencyRecord(String key) {
        if (key == null) return Optional.empty();
        lock.readLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(FIND_IDEMPOTENCY)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new IdempotencyRecord(
                        rs.getString("idem_key"),
                        rs.getString("request_hash"),
                        rs.getInt("status_code"),
                        rs.getString("response_body"),
                        rs.getString("created_at")));
            }
        } catch (SQLException e) {
            throw new RuntimeException("findIdempotencyRecord failed", e);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public void saveIdempotencyRecord(IdempotencyRecord record) {
        Objects.requireNonNull(record, "record cannot be null");
        lock.writeLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(INSERT_IDEMPOTENCY)) {
            ps.setString(1, record.key());
            ps.setString(2, record.requestHash());
            ps.setInt(3, record.statusCode());
            ps.setString(4, record.responseBody());
            ps.setString(5, record.createdAt());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("saveIdempotencyRecord failed", e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    // ---------- ContactRepository implementation ----------

    @Override
    public Optional<Contact> findById(UUID id) {
        lock.readLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(SELECT_BY_ID)) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
            return Optional.empty();
        } catch (SQLException e) {
            throw new RuntimeException("findById failed for id=" + id, e);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<Contact> findAll() {
        lock.readLock().lock();
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(SELECT_ALL)) {
            List<Contact> result = new ArrayList<>();
            while (rs.next()) {
                result.add(mapRow(rs));
            }
            return Collections.unmodifiableList(result);
        } catch (SQLException e) {
            throw new RuntimeException("findAll failed", e);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<Contact> fullTextSearch(String query) {
        if (query == null || query.isBlank()) return List.of();
        String pattern = "%" + escapeLike(query.trim().toLowerCase(Locale.ROOT)) + "%";
        lock.readLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(SEARCH)) {
            ps.setString(1, pattern);
            ps.setString(2, pattern);
            ps.setString(3, pattern);
            ps.setString(4, pattern);
            try (ResultSet rs = ps.executeQuery()) {
                List<Contact> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(mapRow(rs));
                }
                return Collections.unmodifiableList(result);
            }
        } catch (SQLException e) {
            throw new RuntimeException("fullTextSearch failed for query=" + query, e);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<Contact> filterByStatus(ContactStatus status) {
        lock.readLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM contacts WHERE status = ?")) {
            ps.setString(1, status.name());
            try (ResultSet rs = ps.executeQuery()) {
                List<Contact> result = new ArrayList<>();
                while (rs.next()) result.add(mapRow(rs));
                return Collections.unmodifiableList(result);
            }
        } catch (SQLException e) {
            throw new RuntimeException("filterByStatus failed", e);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public List<Contact> filterByCreatedDateRange(LocalDate fromInclusive, LocalDate toInclusive) {
        // Build query dynamically based on which bounds are provided
        StringBuilder sql = new StringBuilder("SELECT * FROM contacts WHERE 1=1");
        if (fromInclusive != null) sql.append(" AND date(created_at) >= ?");
        if (toInclusive   != null) sql.append(" AND date(created_at) <= ?");

        lock.readLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(sql.toString())) {
            int idx = 1;
            if (fromInclusive != null) ps.setString(idx++, fromInclusive.toString());
            if (toInclusive   != null) ps.setString(idx,   toInclusive.toString());
            try (ResultSet rs = ps.executeQuery()) {
                List<Contact> result = new ArrayList<>();
                while (rs.next()) result.add(mapRow(rs));
                return Collections.unmodifiableList(result);
            }
        } catch (SQLException e) {
            throw new RuntimeException("filterByCreatedDateRange failed", e);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public Contact save(Contact contact) {
        lock.writeLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(UPSERT)) {
            Optional<Address> addr = contact.getAddress();
            ps.setString(1,  contact.getId().toString());
            ps.setString(2,  contact.getFirstName());
            ps.setString(3,  contact.getLastName());
            ps.setString(4,  joinPipes(contact.getPhones().stream()
                                              .map(PhoneNumber::normalized)
                                              .collect(Collectors.toList())));
            ps.setString(5,  joinPipes(contact.getEmails().stream()
                                              .map(Email::normalized)
                                              .collect(Collectors.toList())));
            ps.setString(6,  addr.map(Address::street).orElse(null));
            ps.setString(7,  addr.map(Address::city).orElse(null));
            ps.setString(8,  addr.map(Address::region).orElse(null));
            ps.setString(9,  addr.map(Address::postalCode).orElse(null));
            ps.setString(10, addr.map(Address::country).orElse(null));
            ps.setString(11, contact.getCreatedAt().toString());
            ps.setString(12, contact.getUpdatedAt().toString());
            ps.setString(13, contact.getStatus().name());
            ps.executeUpdate();
            insertRevision(contact.getId().toString(), "UPSERT", contact);
            return contact;
        } catch (SQLException e) {
            throw new RuntimeException("save failed for contact id=" + contact.getId(), e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public boolean deleteById(UUID id) {
        lock.writeLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(DELETE_BY_ID)) {
            ps.setString(1, id.toString());
            int updated = ps.executeUpdate();
            if (updated > 0) {
                insertRevision(id.toString(), "DELETE", null);
            }
            return updated > 0;
        } catch (SQLException e) {
            throw new RuntimeException("deleteById failed for id=" + id, e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public List<UUID> deleteAllById(List<UUID> ids) {
        List<UUID> removed = new ArrayList<>();
        lock.writeLock().lock();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement(DELETE_BY_ID)) {
                for (UUID id : ids) {
                    ps.setString(1, id.toString());
                    if (ps.executeUpdate() > 0) {
                        removed.add(id);
                    }
                }
                for (UUID removedId : removed) {
                    insertRevision(removedId.toString(), "DELETE", null);
                }
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw new RuntimeException("deleteAllById failed", e);
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("deleteAllById transaction error", e);
        } finally {
            lock.writeLock().unlock();
        }
        return removed;
    }

    @Override
    public List<Contact> saveAll(List<Contact> contacts) {
        if (contacts == null || contacts.isEmpty()) return contacts == null ? List.of() : contacts;
        lock.writeLock().lock();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement(UPSERT)) {
                for (Contact contact : contacts) {
                    Optional<Address> addr = contact.getAddress();
                    ps.setString(1,  contact.getId().toString());
                    ps.setString(2,  contact.getFirstName());
                    ps.setString(3,  contact.getLastName());
                    ps.setString(4,  joinPipes(contact.getPhones().stream()
                                                      .map(PhoneNumber::normalized)
                                                      .collect(Collectors.toList())));
                    ps.setString(5,  joinPipes(contact.getEmails().stream()
                                                      .map(Email::normalized)
                                                      .collect(Collectors.toList())));
                    ps.setString(6,  addr.map(Address::street).orElse(null));
                    ps.setString(7,  addr.map(Address::city).orElse(null));
                    ps.setString(8,  addr.map(Address::region).orElse(null));
                    ps.setString(9,  addr.map(Address::postalCode).orElse(null));
                    ps.setString(10, addr.map(Address::country).orElse(null));
                    ps.setString(11, contact.getCreatedAt().toString());
                    ps.setString(12, contact.getUpdatedAt().toString());
                    ps.setString(13, contact.getStatus().name());
                    ps.addBatch();
                }
                ps.executeBatch();
                for (Contact contact : contacts) {
                    insertRevision(contact.getId().toString(), "UPSERT", contact);
                }
                connection.commit();
            } catch (SQLException e) {
                try { connection.rollback(); } catch (SQLException rb) { /* swallowed — original error wins */ }
                throw new RuntimeException("saveAll failed for batch of " + contacts.size(), e);
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new RuntimeException("saveAll transaction error", e);
        } finally {
            lock.writeLock().unlock();
        }
        return contacts;
    }

    /**
     * Point-in-time lookup: the latest revision at or before {@code asOf}.
     * Empty when the contact did not exist yet at that instant, or when its
     * latest revision at/before {@code asOf} is a DELETE tombstone.
     */
    @Override
    public Optional<Contact> findByIdAsOf(UUID id, LocalDateTime asOf) {
        Objects.requireNonNull(id, "id cannot be null");
        Objects.requireNonNull(asOf, "asOf cannot be null");
        lock.readLock().lock();
        try (PreparedStatement ps = connection.prepareStatement(FIND_REVISION_ASOF)) {
            ps.setString(1, id.toString());
            ps.setString(2, asOf.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                if ("DELETE".equals(rs.getString("event_type"))) return Optional.empty();
                return Optional.of(mapRevision(rs));
            }
        } catch (SQLException e) {
            throw new RuntimeException("findByIdAsOf failed for id=" + id, e);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * WAL mode ensures durability without an explicit flush step.
     * A checkpoint is issued here as a courtesy on graceful shutdown.
     */
    @Override
    public void flush() {
        // WAL mode ensures durability without an explicit flush step.
        // A checkpoint is issued here as a courtesy on graceful shutdown.
        lock.writeLock().lock();
        try {
            if (connection == null || connection.isClosed()) return;
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA wal_checkpoint(PASSIVE)");
            }
        } catch (SQLException e) {
            System.err.println("Warning: WAL checkpoint failed — " + e.getMessage());
        } finally {
            lock.writeLock().unlock();
        }
    }

    // ---------- Mapping helpers ----------

    /**
     * Appends one revision row for a state change. Callers must already hold
     * the write lock. {@code contact == null} writes a DELETE tombstone
     * (snapshot columns NULL); otherwise a full UPSERT snapshot is stored.
     * Undo/redo re-enter through save/delete, so every transition is captured.
     */
    private void insertRevision(String contactId, String eventType, Contact contact) {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_REVISION)) {
            ps.setString(1, contactId);
            ps.setString(2, LocalDateTime.now().toString());
            ps.setString(3, eventType);
            if (contact == null) {
                for (int i = 4; i <= 15; i++) {
                    ps.setNull(i, Types.VARCHAR);
                }
            } else {
                Optional<Address> addr = contact.getAddress();
                ps.setString(4,  contact.getFirstName());
                ps.setString(5,  contact.getLastName());
                ps.setString(6,  joinPipes(contact.getPhones().stream()
                                                .map(PhoneNumber::normalized)
                                                .collect(Collectors.toList())));
                ps.setString(7,  joinPipes(contact.getEmails().stream()
                                                .map(Email::normalized)
                                                .collect(Collectors.toList())));
                ps.setString(8,  addr.map(Address::street).orElse(null));
                ps.setString(9,  addr.map(Address::city).orElse(null));
                ps.setString(10, addr.map(Address::region).orElse(null));
                ps.setString(11, addr.map(Address::postalCode).orElse(null));
                ps.setString(12, addr.map(Address::country).orElse(null));
                ps.setString(13, contact.getCreatedAt().toString());
                ps.setString(14, contact.getUpdatedAt().toString());
                ps.setString(15, contact.getStatus().name());
            }
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("revision insert failed for contact id=" + contactId, e);
        }
    }

    /** Reconstructs a Contact snapshot from a UPSERT revision row. */
    private Contact mapRevision(ResultSet rs) throws SQLException {
        UUID id = UUID.fromString(rs.getString("contact_id"));
        List<PhoneNumber> phones = parsePhones(rs.getString("phones"));
        List<Email> emails = parseEmails(rs.getString("emails"));
        Address address = parseAddress(rs);
        return new Contact(id, rs.getString("first_name"), rs.getString("last_name"),
                           phones, emails, address,
                           LocalDateTime.parse(rs.getString("created_at")),
                           LocalDateTime.parse(rs.getString("updated_at")),
                           ContactStatus.valueOf(rs.getString("status")));
    }

    /** Deserializes a single ResultSet row into a fresh Contact object. */
    private Contact mapRow(ResultSet rs) throws SQLException {
        UUID id             = UUID.fromString(rs.getString("id"));
        String firstName    = rs.getString("first_name");
        String lastName     = rs.getString("last_name");
        List<PhoneNumber> phones = parsePhones(rs.getString("phones"));
        List<Email>       emails = parseEmails(rs.getString("emails"));
        Address address     = parseAddress(rs);
        LocalDateTime createdAt = LocalDateTime.parse(rs.getString("created_at"));
        LocalDateTime updatedAt = LocalDateTime.parse(rs.getString("updated_at"));
        ContactStatus status    = ContactStatus.valueOf(rs.getString("status"));
        return new Contact(id, firstName, lastName, phones, emails,
                           address, createdAt, updatedAt, status);
    }

    private List<PhoneNumber> parsePhones(String cell) {
        if (cell == null || cell.isBlank()) return List.of();
        return Arrays.stream(cell.split("\\|"))
                .filter(s -> !s.isBlank())
                .map(PhoneNumber::new)
                .distinct()
                .collect(Collectors.toList());
    }

    private List<Email> parseEmails(String cell) {
        if (cell == null || cell.isBlank()) return List.of();
        return Arrays.stream(cell.split("\\|"))
                .filter(s -> !s.isBlank())
                .map(Email::new)
                .distinct()
                .collect(Collectors.toList());
    }

    private Address parseAddress(ResultSet rs) throws SQLException {
        String street  = rs.getString("addr_street");
        String city    = rs.getString("addr_city");
        String region  = rs.getString("addr_region");
        String postal  = rs.getString("addr_postal");
        String country = rs.getString("addr_country");
        boolean anyPresent = street != null || city != null || region != null
                          || postal != null || country != null;
        if (!anyPresent) return null;
        try {
            return new Address(street, city, region, postal, country);
        } catch (ValidationException e) {
            // Row-level recovery (Issue 4.4): skip bad address rather than crash
            System.err.println("Warning: skipping corrupt address data — " + e.getMessage());
            return null;
        }
    }

    private String joinPipes(List<String> values) {
        return String.join("|", values);
    }

    /** Escapes SQL LIKE wildcards so user input is matched literally (paired with ESCAPE '\'). */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\")
                    .replace("%", "\\%")
                    .replace("_", "\\_");
    }

    @Override
    public void close() {
        lock.writeLock().lock();
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException e) {
            System.err.println("Warning: failed to close SQLite connection — " + e.getMessage());
        } finally {
            lock.writeLock().unlock();
        }
    }
}
