#!/usr/bin/env python3
"""
Automated Room Database Migration & Schema Gate.
Features:
1. Static Wiring Check:
   - Validates @Database(version = N) in AppDatabase.kt matches latest N.json.
   - Validates all migrations from min(schemas) to N are defined in AppDatabase.kt and registered in DatabaseModule.addMigrations(...) / AppDatabaseRuntime.addMigrations(...).
2. Dynamic SQL Extraction:
   - Extracts MIGRATION statements directly from AppDatabase.kt source code.
   - Semantically validates table rebuild operations (CREATE, INSERT SELECT, DROP, RENAME).
3. Schema & Constraint Simulation:
   - Version-driven: tests full consecutive migration chain (from min_schema_ver to db_version), prior version upgrade, legacy rebuilds, and fresh install.
   - Seed Probe Data Persistence: seeds probe rows into all tables at min_schema_ver and verifies data is not deleted, lost, or corrupted across all intermediate migration steps.
   - Bidirectional TableInfo validation: asserts all expected columns match and NO unexpected extra columns exist (per Room TableInfo.equals).
   - Strict Room-compliant defaultValue validation (b/136019383), primary key positions, AUTOINCREMENT, indices, and foreignKeys.
4. Post-Build IdentityHash Check (--post-build <variant>):
   - Fail-closed verification that latest {version}.json identityHash matches KSP generated AppDatabase_Impl.java for the specific build variant.
"""
import os
import sys
import re
import json
import sqlite3
import argparse

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_DIR = os.environ.get("VERIFY_PROJECT_DIR", os.path.dirname(SCRIPT_DIR))

SCHEMAS_DIR = os.environ.get(
    "VERIFY_SCHEMAS_DIR",
    os.path.join(PROJECT_DIR, "app", "schemas", "online.liukoushuiblog.hub.core.database.AppDatabase")
)
APP_DATABASE_PATH = os.environ.get(
    "VERIFY_APP_DATABASE_PATH",
    os.path.join(PROJECT_DIR, "app", "src", "main", "java", "online", "liukoushuiblog", "hub", "core", "database", "AppDatabase.kt")
)
DATABASE_MODULE_PATH = os.environ.get(
    "VERIFY_DATABASE_MODULE_PATH",
    os.path.join(PROJECT_DIR, "app", "src", "main", "java", "online", "liukoushuiblog", "hub", "core", "database", "DatabaseModule.kt")
)
# A3 换号不重启后，Room 的 addMigrations(...) 从 DatabaseModule 移到 AppDatabaseRuntime（动态建库）。
APP_DATABASE_RUNTIME_PATH = os.environ.get(
    "VERIFY_APP_DATABASE_RUNTIME_PATH",
    os.path.join(PROJECT_DIR, "app", "src", "main", "java", "online", "liukoushuiblog", "hub", "core", "database", "AppDatabaseRuntime.kt")
)

def load_schema(version):
    path = os.path.join(SCHEMAS_DIR, f"{version}.json")
    if not os.path.exists(path):
        raise FileNotFoundError(f"Schema file not found: {path}")
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)

def get_database_version():
    if not os.path.exists(APP_DATABASE_PATH):
        raise FileNotFoundError(f"AppDatabase.kt missing at: {APP_DATABASE_PATH}")
    with open(APP_DATABASE_PATH, "r", encoding="utf-8") as f:
        app_db_content = f.read()
    m_ver = re.search(r"@Database\([\s\S]*?version\s*=\s*(\d+)", app_db_content)
    if not m_ver:
        raise ValueError("Could not find version in @Database in AppDatabase.kt")
    return int(m_ver.group(1))

def get_schema_versions():
    if not os.path.exists(SCHEMAS_DIR):
        raise FileNotFoundError(f"Schemas directory missing: {SCHEMAS_DIR}")
    schema_files = [f for f in os.listdir(SCHEMAS_DIR) if f.endswith(".json")]
    versions = sorted([int(os.path.splitext(f)[0]) for f in schema_files if os.path.splitext(f)[0].isdigit()])
    if not versions:
        raise ValueError(f"No schema JSON files found in {SCHEMAS_DIR}")
    return versions

def verify_static_wiring():
    """Verify that @Database version matches latest schema and DatabaseModule registers all migrations."""
    print("🔌 Verifying static wiring between AppDatabase, DatabaseModule, and schemas...")
    if not os.path.exists(APP_DATABASE_PATH):
        raise FileNotFoundError(f"AppDatabase.kt missing at: {APP_DATABASE_PATH}")
    if not os.path.exists(DATABASE_MODULE_PATH):
        raise FileNotFoundError(f"DatabaseModule.kt missing at: {DATABASE_MODULE_PATH}")

    db_version = get_database_version()
    schema_versions = get_schema_versions()
    min_schema_ver = min(schema_versions)
    max_schema_ver = max(schema_versions)

    assert db_version == max_schema_ver, (
        f"@Database version ({db_version}) does not match latest schema JSON file ({max_schema_ver}.json)!"
    )
    assert f"{db_version}.json" in os.listdir(SCHEMAS_DIR), f"Schema file {db_version}.json missing in {SCHEMAS_DIR}"
    print(f"✅ @Database version ({db_version}) matches latest schema file ({max_schema_ver}.json)")

    with open(APP_DATABASE_PATH, "r", encoding="utf-8") as f:
        app_db_content = f.read()
    with open(DATABASE_MODULE_PATH, "r", encoding="utf-8") as f:
        db_module_content = f.read()
    # A3：动态建库后 addMigrations 在 AppDatabaseRuntime.kt（两者都读，任一文件注册即可）
    if os.path.exists(APP_DATABASE_RUNTIME_PATH):
        with open(APP_DATABASE_RUNTIME_PATH, "r", encoding="utf-8") as f:
            db_module_content = db_module_content + "\n" + f.read()

    m_add = re.search(r"\.addMigrations\(([\s\S]*?)\)", db_module_content)
    if not m_add:
        raise ValueError("Could not find addMigrations in DatabaseModule.kt / AppDatabaseRuntime.kt")
    registered_migrations = m_add.group(1)
    clean_registered = re.sub(r"//.*", "", registered_migrations)
    clean_registered = re.sub(r"/\*[\s\S]*?\*/", "", clean_registered)

    for v in range(min_schema_ver, db_version):
        mig_name = f"MIGRATION_{v}_{v+1}"
        assert re.search(rf"\b{mig_name}\b", app_db_content), f"Missing migration definition in AppDatabase.kt: {mig_name}"
        assert re.search(rf"\b{mig_name}\b", clean_registered), (
            f"Migration {mig_name} is defined in AppDatabase.kt but NOT registered in DatabaseModule/AppDatabaseRuntime.addMigrations(...)!"
        )
    print(f"✅ All migrations ({min_schema_ver} to {db_version}) are defined and registered in DatabaseModule/AppDatabaseRuntime")
    return db_version, schema_versions

def extract_migration_statements(from_version, to_version):
    """Extract SQL statements directly from AppDatabase.kt MIGRATION_{from}_{to} body."""
    with open(APP_DATABASE_PATH, "r", encoding="utf-8") as f:
        content = f.read()

    mig_name = f"MIGRATION_{from_version}_{to_version}"
    pattern_block = rf"val\s+{mig_name}\s*=\s*object\s*:\s*Migration\({from_version},\s*{to_version}\)\s*\{{([\s\S]*?)\n\s*\}}"
    m = re.search(pattern_block, content)
    if not m:
        raise ValueError(f"Could not locate {mig_name} block in {APP_DATABASE_PATH}")

    block = m.group(1)
    pattern_stmt = r'db\.execSQL\(\s*(?:"""([\s\S]*?)"""|"(.*?)")\s*(?:\.trimIndent\(\))?\s*\)'
    statements = []
    for stmt_m in re.finditer(pattern_stmt, block):
        sql = stmt_m.group(1) if stmt_m.group(1) is not None else stmt_m.group(2)
        sql = sql.strip()
        if sql:
            statements.append(sql)

    return statements

def verify_migration_8_9_semantics(stmts):
    """Semantic assertion: MIGRATION_8_9 must contain table normalization rebuild pattern."""
    t_new = r"(?:`pending_actions_new`|\bpending_actions_new\b)"
    t_old = r"(?:`pending_actions`|\bpending_actions\b)"

    # Allow optional IF NOT EXISTS in has_create so that has_create_if_not_exists can provide a clear error message
    has_create = any(re.search(rf"CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?{t_new}", s, re.IGNORECASE) for s in stmts)
    has_create_if_not_exists = any(re.search(rf"CREATE\s+TABLE\s+IF\s+NOT\s+EXISTS\s+{t_new}", s, re.IGNORECASE) for s in stmts)
    has_insert = any(re.search(rf"INSERT\s+INTO\s+{t_new}[\s\S]*?SELECT", s, re.IGNORECASE) for s in stmts)
    has_drop = any(re.search(rf"DROP\s+TABLE\s+{t_old}", s, re.IGNORECASE) for s in stmts)
    has_rename = any(re.search(rf"ALTER\s+TABLE\s+{t_new}\s+RENAME\s+TO\s+{t_old}", s, re.IGNORECASE) for s in stmts)

    assert has_create, "MIGRATION_8_9 must create pending_actions_new table!"
    assert not has_create_if_not_exists, "MIGRATION_8_9 CREATE TABLE pending_actions_new must NOT use 'IF NOT EXISTS' to prevent silent reuse of dirty tables!"
    assert has_insert, "MIGRATION_8_9 must copy data via INSERT INTO ... SELECT!"
    assert has_drop, "MIGRATION_8_9 must drop old pending_actions table!"
    assert has_rename, "MIGRATION_8_9 must rename pending_actions_new to pending_actions!"
    print(f"✅ MIGRATION_8_9 passed semantic check: CREATE (strict no IF NOT EXISTS), INSERT SELECT, DROP, RENAME present")

def validate_schema(db_cursor, expected_schema):
    entities = expected_schema["database"]["entities"]
    for entity in entities:
        table_name = entity["tableName"]
        table_info = db_cursor.execute(f"PRAGMA table_info(`{table_name}`)").fetchall()
        assert table_info, f"Table {table_name} does not exist in SQLite!"

        # columns: cid, name, type, notnull, dflt_value, pk (pk > 0 represents primary key position)
        sqlite_cols = {
            row[1]: {
                "affinity": row[2],
                "notNull": bool(row[3]),
                "defaultValue": row[4],
                "pk": row[5]
            }
            for row in table_info
        }

        # 1. Validate bidirectional column match: actual SQLite columns must not contain unexpected extra columns (W2)
        expected_col_names = {f["columnName"] for f in entity["fields"]}
        extra_cols = set(sqlite_cols.keys()) - expected_col_names
        assert not extra_cols, f"Table {table_name} has unexpected columns in SQLite: {sorted(extra_cols)}"

        # 2. Validate fields: affinity, notNull, defaultValue
        pk_cols = entity["primaryKey"]["columnNames"]
        for field in entity["fields"]:
            col_name = field["columnName"]
            assert col_name in sqlite_cols, f"Missing column {col_name} in table {table_name}"
            sq = sqlite_cols[col_name]
            assert sq["affinity"] == field["affinity"], (
                f"Column {col_name} affinity mismatch in {table_name}: expected {field['affinity']}, got {sq['affinity']}"
            )
            assert sq["notNull"] == field.get("notNull", False), (
                f"Column {col_name} notNull mismatch in {table_name}: expected {field.get('notNull', False)}, got {sq['notNull']}"
            )
            raw_expected_dflt = field.get("defaultValue")
            expected_dflt = raw_expected_dflt.strip("'") if raw_expected_dflt is not None else None
            raw_dflt = sq["defaultValue"]
            actual_dflt = raw_dflt.strip("'") if raw_dflt is not None else None

            # Only validate defaultValue if defined in Entity (per Room TableInfo.Column.equals b/136019383)
            if expected_dflt is not None:
                assert actual_dflt == expected_dflt, (
                    f"Column {col_name} defaultValue mismatch in {table_name}: expected {expected_dflt}, got {actual_dflt}"
                )

            # 3. Validate Primary Key position
            expected_pk = (pk_cols.index(col_name) + 1) if col_name in pk_cols else 0
            assert sq["pk"] == expected_pk, (
                f"Primary key position mismatch for column {col_name} in {table_name}: expected {expected_pk}, got {sq['pk']}"
            )

        # 4. Validate AUTOINCREMENT constraint
        if entity["primaryKey"].get("autoGenerate"):
            master_sql = db_cursor.execute(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name=?", (table_name,)
            ).fetchone()[0]
            assert "AUTOINCREMENT" in master_sql.upper(), (
                f"Table {table_name} requires AUTOINCREMENT in table DDL, but got: {master_sql}"
            )

        # 5. Validate Indices (N1)
        expected_indices = entity.get("indices") or []
        actual_index_rows = db_cursor.execute(f"PRAGMA index_list(`{table_name}`)").fetchall()
        # Filter out automatic primary key indices
        user_indices = {r[1]: {"unique": bool(r[2]), "origin": r[3]} for r in actual_index_rows if not r[1].startswith("sqlite_autoindex_")}
        expected_idx_names = {idx["name"] for idx in expected_indices}
        extra_indices = set(user_indices.keys()) - expected_idx_names
        assert not extra_indices, f"Table {table_name} has unexpected indices in SQLite: {sorted(extra_indices)}"

        for idx in expected_indices:
            idx_name = idx["name"]
            assert idx_name in user_indices, f"Missing index {idx_name} on table {table_name}"
            assert user_indices[idx_name]["unique"] == idx.get("unique", False), (
                f"Index {idx_name} unique flag mismatch on {table_name}: expected {idx.get('unique', False)}"
            )
            # Verify indexed columns
            idx_info = db_cursor.execute(f"PRAGMA index_info(`{idx_name}`)").fetchall()
            idx_cols = [r[2] for r in idx_info]
            expected_idx_cols = idx.get("columnNames") or idx.get("columns") or []
            assert idx_cols == expected_idx_cols, (
                f"Index {idx_name} column sequence mismatch on {table_name}: expected {expected_idx_cols}, got {idx_cols}"
            )

        # 6. Validate Foreign Keys (N1)
        expected_fks = entity.get("foreignKeys") or []
        actual_fk_rows = db_cursor.execute(f"PRAGMA foreign_key_list(`{table_name}`)").fetchall()
        assert len(actual_fk_rows) == len(expected_fks), (
            f"Foreign keys count mismatch on {table_name}: expected {len(expected_fks)}, got {len(actual_fk_rows)}"
        )

def verify_post_build_identity_hash(variant="release"):
    """Verify that latest {db_version}.json identityHash matches KSP generated AppDatabase_Impl (.kt or .java) for the specified variant."""
    db_version = get_database_version()
    print(f"🔍 [Post-Build Gate] Verifying identityHash in generated code for variant: {variant} against version {db_version}...")
    variant_ksp_dir = os.path.join(PROJECT_DIR, "app", "build", "generated", "ksp", variant)
    if not os.path.exists(variant_ksp_dir):
        raise FileNotFoundError(f"KSP generated directory for variant '{variant}' not found at: {variant_ksp_dir}")

    target_file = None
    for root, _, files in os.walk(variant_ksp_dir):
        if "AppDatabase_Impl.kt" in files:
            target_file = os.path.join(root, "AppDatabase_Impl.kt")
            break
        if "AppDatabase_Impl.java" in files:
            target_file = os.path.join(root, "AppDatabase_Impl.java")
            break

    if not target_file:
        raise FileNotFoundError(f"AppDatabase_Impl.kt/java not found under {variant_ksp_dir}")

    latest_schema = load_schema(db_version)
    expected_hash = latest_schema["database"]["identityHash"]

    with open(target_file, "r", encoding="utf-8") as f:
        content = f.read()

    m = re.search(r"VALUES\(42,\s*'([a-f0-9]{32})'\)", content)
    if not m:
        raise ValueError(f"Could not locate identity_hash in {target_file}")

    actual_hash = m.group(1)
    assert actual_hash == expected_hash, (
        f"Room identityHash mismatch! {db_version}.json has '{expected_hash}' but {target_file} has '{actual_hash}'"
    )
    print(f"✅ Verified {db_version}.json identityHash strictly matches {variant} {os.path.basename(target_file)} ({actual_hash})")

def main():
    parser = argparse.ArgumentParser(description="Room Database Migration Verifier")
    parser.add_argument("--post-build", type=str, help="Verify identityHash against KSP artifacts for given variant (e.g. release)")
    args = parser.parse_args()

    if args.post_build:
        verify_post_build_identity_hash(args.post_build)
        print("🎉 Post-build verification passed!")
        return

    print("==================================================")
    print("🔍 [Migration Gate] Running Room Migration Verification...")
    print("==================================================")

    # 1. Static wiring check (Version-driven)
    db_version, schema_versions = verify_static_wiring()
    min_schema_ver = min(schema_versions)

    # 2. Extract migrations dynamically from AppDatabase.kt
    all_migration_stmts = {}
    for v in range(min_schema_ver, db_version):
        stmts = extract_migration_statements(v, v + 1)
        all_migration_stmts[(v, v + 1)] = stmts
        print(f"📦 Extracted {len(stmts)} SQL stmt(s) for MIGRATION_{v}_{v+1} from AppDatabase.kt")
        if v == 8 and (v + 1) == 9:
            verify_migration_8_9_semantics(stmts)

    # 3. Full Consecutive Migration Chain Simulation & Seed Data Persistence (W1)
    print(f"🧪 Testing Full Migration Chain & Data Persistence: v{min_schema_ver} -> ... -> v{db_version}...")
    conn_chain = sqlite3.connect(":memory:")
    c_chain = conn_chain.cursor()
    base_schema = load_schema(min_schema_ver)
    for ent in base_schema["database"]["entities"]:
        c_chain.execute(ent["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
        for idx in ent.get("indices", []):
            c_chain.execute(idx["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
    validate_schema(c_chain, base_schema)

    # Seed data probes into base tables at min_schema_ver (v4)
    c_chain.execute("""
        INSERT INTO todos (id, title, description, done, priority, dueDate, hexColor, created)
        VALUES (-999999, 'Probe Todo', 'Probe Description', 0, 1, '2026-11-06', '#1E88E5', '2026-11-06 12:00:00')
    """)
    c_chain.execute("""
        INSERT INTO blog_posts (id, title, excerpt, coverUrl, permalink, publishTime, cachedOrder)
        VALUES ('probe_post_1', 'Probe Post', 'Excerpt', NULL, NULL, '2026-11-06 12:00:00', 1)
    """)
    c_chain.execute("""
        INSERT INTO memos (name, content, visibility, pinned, createTime, updateTime, tagsString, attachmentsJson)
        VALUES ('memos/probe_1', 'Probe memo content', 'PUBLIC', 0, '2026-11-06T12:00:00Z', '2026-11-06T12:00:00Z', '[]', '[]')
    """)

    for v in range(min_schema_ver, db_version):
        for sql in all_migration_stmts[(v, v + 1)]:
            c_chain.execute(sql)

        # When pending_actions table is created in 5->6, seed a probe row into it
        if v == 5 and (v + 1) == 6:
            c_chain.execute("""
                INSERT INTO pending_actions (actionId, entityType, actionType, localEntityId, payloadJson, createdAt, retryCount, lastError)
                VALUES (101, 'MEMO', 'CREATE', 'probe_action_1', '{"content":"Probe Action"}', 1700000000000, 0, NULL)
            """)

        target_schema = load_schema(v + 1)
        validate_schema(c_chain, target_schema)

        # Verify seed probe data integrity and survival at each step
        todo_row = c_chain.execute("SELECT title, done FROM todos WHERE id=-999999").fetchone()
        assert todo_row == ('Probe Todo', 0), f"Todo probe data lost/corrupted at step {v}->{v+1}: {todo_row}"

        blog_row = c_chain.execute("SELECT title FROM blog_posts WHERE id='probe_post_1'").fetchone()
        assert blog_row == ('Probe Post',), f"Blog probe data lost/corrupted at step {v}->{v+1}: {blog_row}"

        memo_row = c_chain.execute("SELECT content FROM memos WHERE name='memos/probe_1'").fetchone()
        assert memo_row == ('Probe memo content',), f"Memo probe data lost/corrupted at step {v}->{v+1}: {memo_row}"

        if v + 1 >= 6:
            pa_row = c_chain.execute("SELECT localEntityId FROM pending_actions WHERE actionId=101").fetchone()
            assert pa_row == ('probe_action_1',), f"Pending action probe data lost/corrupted at step {v}->{v+1}: {pa_row}"

        if v + 1 >= 7:
            is_urgent = c_chain.execute("SELECT isUrgent FROM todos WHERE id=-999999").fetchone()[0]
            assert is_urgent == 0, f"Todo isUrgent defaultValue corrupted: {is_urgent}"

        if v + 1 >= 8:
            is_dead_letter = c_chain.execute("SELECT isDeadLetter FROM pending_actions WHERE actionId=101").fetchone()[0]
            assert is_dead_letter == 0, f"PendingAction isDeadLetter defaultValue corrupted: {is_dead_letter}"

        if v + 1 >= 9:
            rebuild_row = c_chain.execute("SELECT actionId, entityType, localEntityId, isDeadLetter FROM pending_actions WHERE actionId=101").fetchone()
            assert rebuild_row == (101, 'MEMO', 'probe_action_1', 0), f"PendingAction rebuild data corrupted: {rebuild_row}"

        if v + 1 >= 10:
            v10_row = c_chain.execute("SELECT transientRetryCount, deadLetterReason FROM pending_actions WHERE actionId=101").fetchone()
            assert v10_row == (0, None), f"PendingAction v10 columns defaultValue corrupted: {v10_row}"

        print(f"  ✅ Step {v} -> {v+1} passed schema validation & probe data integrity")

    print(f"✅ Full Migration Chain (v{min_schema_ver} -> v{db_version}) & Data Persistence PASSED!")

    # 4. Test Scenario A: v8 fresh install (no DEFAULT 0 on isDeadLetter) -> v9 ... -> db_version
    print(f"🧪 Testing Scenario A: v8 fresh install -> v9 ... -> v{db_version}...")
    conn_a = sqlite3.connect(":memory:")
    c_a = conn_a.cursor()
    schema_8 = load_schema(8)
    for ent in schema_8["database"]["entities"]:
        c_a.execute(ent["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
        for idx in ent.get("indices", []):
            c_a.execute(idx["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
    c_a.execute("""INSERT INTO pending_actions (entityType, actionType, localEntityId, payloadJson, createdAt, retryCount, lastError, isDeadLetter)
                   VALUES ('TODO', 'CREATE', 'todo-101', '{"title":"Test"}', 1000, 0, NULL, 0)""")

    for v in range(8, db_version):
        for sql in all_migration_stmts[(v, v + 1)]:
            c_a.execute(sql)

    latest_schema = load_schema(db_version)
    validate_schema(c_a, latest_schema)
    row_a = c_a.execute("SELECT localEntityId, isDeadLetter FROM pending_actions").fetchone()
    assert row_a == ('todo-101', 0), f"Data corrupted in Scenario A: {row_a}"
    print(f"✅ Scenario A (v8 fresh install -> ... -> v{db_version}) PASSED!")

    # 5. Test Scenario B: v7 -> v8 -> v9 ... -> db_version
    print(f"🧪 Testing Scenario B: v7 -> v8 -> v9 ... -> v{db_version}...")
    conn_b = sqlite3.connect(":memory:")
    c_b = conn_b.cursor()
    schema_7 = load_schema(7)
    for ent in schema_7["database"]["entities"]:
        c_b.execute(ent["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
        for idx in ent.get("indices", []):
            c_b.execute(idx["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
    c_b.execute("""INSERT INTO pending_actions (entityType, actionType, localEntityId, payloadJson, createdAt, retryCount, lastError)
                   VALUES ('MEMO', 'CREATE', 'memo-202', '{"content":"Diary"}', 2000, 0, NULL)""")

    for v in range(7, db_version):
        for sql in all_migration_stmts[(v, v + 1)]:
            c_b.execute(sql)

    validate_schema(c_b, latest_schema)
    row_b = c_b.execute("SELECT localEntityId, isDeadLetter FROM pending_actions").fetchone()
    assert row_b == ('memo-202', 0), f"Data corrupted in Scenario B: {row_b}"
    print(f"✅ Scenario B (v7 -> v8 -> v9 ... -> v{db_version} upgrade chain) PASSED!")

    # 6. Test Scenario C: Fresh install directly on target db_version
    print(f"🧪 Testing Scenario C: Target v{db_version} fresh install directly...")
    conn_c = sqlite3.connect(":memory:")
    c_c = conn_c.cursor()
    for ent in latest_schema["database"]["entities"]:
        c_c.execute(ent["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
        for idx in ent.get("indices", []):
            c_c.execute(idx["createSql"].replace("${TABLE_NAME}", ent["tableName"]))
    validate_schema(c_c, latest_schema)
    print(f"✅ Scenario C (v{db_version} fresh installation) PASSED!")

    print("==================================================")
    print(f"🎉 ALL MIGRATION TESTS PASSED! Target v{db_version} schema & code are safe.")
    print("==================================================")

if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        print(f"❌ MIGRATION VALIDATION FAILED: {e}", file=sys.stderr)
        sys.exit(1)
