#!/usr/bin/env python3
"""
Self-Test & Mutation Suite for verify_migrations.py Gate.
Verifies that verify_migrations.py correctly catches all classes of database migration regressions:
- Version mismatch
- Unregistered / commented-out migrations
- Empty migration bodies
- Missing primary key / AUTOINCREMENT
- Missing DEFAULT values
- Missing table renames
- Prohibited IF NOT EXISTS in rebuilds
- Future v10 erroneous migration DDL (proves version-driven gate works)
- Unexpected extra columns without schema synchronization (W2)
- Erroneous early migration in chain like MIGRATION_5_6 (W1)
- Data loss / drop during migration like DELETE FROM memos (W1 seed probe)
- Post-build identityHash validation (N2)
- Index mismatch / extra index (N1)
"""
import os
import sys
import re
import shutil
import tempfile
import subprocess

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_DIR = os.path.dirname(SCRIPT_DIR)
VERIFY_SCRIPT = os.path.join(SCRIPT_DIR, "verify_migrations.py")

REAL_SCHEMAS_DIR = os.path.join(PROJECT_DIR, "app", "schemas", "online.liukoushuiblog.hub.core.database.AppDatabase")
REAL_APP_DB = os.path.join(PROJECT_DIR, "app", "src", "main", "java", "online", "liukoushuiblog", "hub", "core", "database", "AppDatabase.kt")
REAL_DB_MODULE = os.path.join(PROJECT_DIR, "app", "src", "main", "java", "online", "liukoushuiblog", "hub", "core", "database", "DatabaseModule.kt")
REAL_DB_RUNTIME = os.path.join(PROJECT_DIR, "app", "src", "main", "java", "online", "liukoushuiblog", "hub", "core", "database", "AppDatabaseRuntime.kt")

def run_gate(temp_dir, extra_args=None):
    env = os.environ.copy()
    env["VERIFY_PROJECT_DIR"] = temp_dir
    env["VERIFY_SCHEMAS_DIR"] = os.path.join(temp_dir, "schemas")
    env["VERIFY_APP_DATABASE_PATH"] = os.path.join(temp_dir, "AppDatabase.kt")
    env["VERIFY_DATABASE_MODULE_PATH"] = os.path.join(temp_dir, "DatabaseModule.kt")
    env["VERIFY_APP_DATABASE_RUNTIME_PATH"] = os.path.join(temp_dir, "AppDatabaseRuntime.kt")
    cmd = [sys.executable, VERIFY_SCRIPT]
    if extra_args:
        cmd.extend(extra_args)
    res = subprocess.run(cmd, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    return res.returncode, res.stdout, res.stderr

def setup_sandbox(temp_dir):
    shutil.rmtree(temp_dir, ignore_errors=True)
    os.makedirs(temp_dir, exist_ok=True)
    schemas_dst = os.path.join(temp_dir, "schemas")
    shutil.copytree(REAL_SCHEMAS_DIR, schemas_dst)
    shutil.copy2(REAL_APP_DB, os.path.join(temp_dir, "AppDatabase.kt"))
    shutil.copy2(REAL_DB_MODULE, os.path.join(temp_dir, "DatabaseModule.kt"))
    shutil.copy2(REAL_DB_RUNTIME, os.path.join(temp_dir, "AppDatabaseRuntime.kt"))

def setup_mock_ksp(temp_dir, variant="release", identity_hash="19771ab036a165036e4fcac17684f8c9"):
    ksp_dir = os.path.join(temp_dir, "app", "build", "generated", "ksp", variant, "online", "liukoushuiblog", "hub", "core", "database")
    os.makedirs(ksp_dir, exist_ok=True)
    impl_path = os.path.join(ksp_dir, "AppDatabase_Impl.java")
    with open(impl_path, "w", encoding="utf-8") as f:
        f.write(f"""package online.liukoushuiblog.hub.core.database;
public class AppDatabase_Impl extends AppDatabase {{
    public void createAllTables() {{
        // mock Room master table insert
        db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '{identity_hash}')");
    }}
}}
""")

def test_mutations():
    print("==================================================")
    print("🧪 Running Mutation Tests on verify_migrations.py Gate...")
    print("==================================================")

    with tempfile.TemporaryDirectory() as temp_dir:
        # 1. Baseline: Untouched files must PASS (exit 0)
        setup_sandbox(temp_dir)
        code, stdout, stderr = run_gate(temp_dir)
        assert code == 0, f"Baseline must exit 0, but got {code}! Stderr: {stderr}"
        print("✅ Baseline (Untouched): PASSED (exit 0)")

        # 2. M1: Version mismatch (@Database version = N+1 without (N+1).json)
        setup_sandbox(temp_dir)
        app_db = os.path.join(temp_dir, "AppDatabase.kt")
        with open(app_db, "r") as f:
            content = f.read()
        m_ver = re.search(r"version\s*=\s*(\d+)", content)
        assert m_ver, "Cannot locate @Database version in AppDatabase.kt"
        cur_ver = int(m_ver.group(1))
        next_ver = cur_ver + 1
        content = content.replace(f"version = {cur_ver}", f"version = {next_ver}")
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M1 (version mismatch) must fail, but passed!"
        print("✅ M1 (Version mismatch): CAUGHT (exit != 0)")

        # 3. M2: Unregistered migration (Remove MIGRATION_8_9 from AppDatabaseRuntime.kt)
        setup_sandbox(temp_dir)
        db_mod = os.path.join(temp_dir, "AppDatabaseRuntime.kt")
        with open(db_mod, "r") as f:
            content = f.read()
        assert "AppDatabase.MIGRATION_8_9" in content
        content = content.replace("AppDatabase.MIGRATION_8_9", "")
        with open(db_mod, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M2 (unregistered migration) must fail, but passed!"
        print("✅ M2 (Unregistered migration): CAUGHT (exit != 0)")

        # 4. M3: Commented-out migration (// AppDatabase.MIGRATION_8_9)
        setup_sandbox(temp_dir)
        with open(db_mod, "r") as f:
            content = f.read()
        assert "AppDatabase.MIGRATION_8_9" in content
        content = content.replace("AppDatabase.MIGRATION_8_9", "// AppDatabase.MIGRATION_8_9")
        with open(db_mod, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M3 (commented-out migration) must fail, but passed!"
        print("✅ M3 (Commented-out migration): CAUGHT (exit != 0)")

        # 5. M4: Truly empty migration body for MIGRATION_8_9
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        m_8_9_sig = "val MIGRATION_8_9 = object : Migration(8, 9) {"
        assert m_8_9_sig in content
        content = re.sub(
            r"val\s+MIGRATION_8_9\s*=\s*object\s*:\s*Migration\(8,\s*9\)\s*\{[\s\S]*?\n\s*\}",
            "val MIGRATION_8_9 = object : Migration(8, 9) {\n            override fun migrate(db: SupportSQLiteDatabase) {\n                // completely empty\n            }\n        }",
            content
        )
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M4 (truly empty migration body) must fail, but passed!"
        print("✅ M4 (Truly empty migration body): CAUGHT (exit != 0)")

        # 6. M5: Missing PRIMARY KEY AUTOINCREMENT
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        pk_line = "`actionId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL"
        assert pk_line in content
        content = content.replace(pk_line, "`actionId` INTEGER NOT NULL")
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M5 (missing PK AUTOINCREMENT) must fail, but passed!"
        print("✅ M5 (Missing PK AUTOINCREMENT): CAUGHT (exit != 0)")

        # 7. M6: Missing DEFAULT 0 on isDeadLetter
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        dflt_line = "`isDeadLetter` INTEGER NOT NULL DEFAULT 0"
        assert dflt_line in content
        content = content.replace(dflt_line, "`isDeadLetter` INTEGER NOT NULL")
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M6 (missing DEFAULT 0) must fail, but passed!"
        print("✅ M6 (Missing DEFAULT 0): CAUGHT (exit != 0)")

        # 8. M7: Missing table RENAME
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        rename_line = 'db.execSQL("ALTER TABLE `pending_actions_new` RENAME TO `pending_actions`")'
        assert rename_line in content
        content = content.replace(rename_line, "// missing rename")
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M7 (missing table rename) must fail, but passed!"
        print("✅ M7 (Missing table rename): CAUGHT (exit != 0)")

        # 9. M8: CREATE TABLE IF NOT EXISTS (assert unambiguous error message)
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        create_line = "CREATE TABLE `pending_actions_new`"
        assert create_line in content
        content = content.replace(create_line, "CREATE TABLE IF NOT EXISTS `pending_actions_new`")
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M8 (CREATE TABLE IF NOT EXISTS) must fail, but passed!"
        assert "must NOT use 'IF NOT EXISTS'" in stderr, f"M8 must report IF NOT EXISTS error, but got: {stderr}"
        print("✅ M8 (Prohibited IF NOT EXISTS with clear message): CAUGHT (exit != 0)")

        # 10. M9: Future v(N+1) with erroneous migration DDL
        setup_sandbox(temp_dir)
        cur_schema_path = os.path.join(temp_dir, "schemas", f"{cur_ver}.json")
        next_schema_path = os.path.join(temp_dir, "schemas", f"{next_ver}.json")
        with open(cur_schema_path, "r") as f:
            cur_schema_data = f.read()
        next_schema_data = cur_schema_data.replace(f'"version": {cur_ver}', f'"version": {next_ver}')
        with open(next_schema_path, "w") as f:
            f.write(next_schema_data)

        with open(app_db, "r") as f:
            content = f.read()
        assert f"version = {cur_ver}" in content
        content = content.replace(f"version = {cur_ver}", f"version = {next_ver}")
        next_mig_name = f"MIGRATION_{cur_ver}_{next_ver}"
        future_mig = f"""
        val {next_mig_name} = object : Migration({cur_ver}, {next_ver}) {{
            override fun migrate(db: SupportSQLiteDatabase) {{
                db.execSQL("ALTER TABLE nonexistent_table ADD COLUMN bad_column TEXT")
            }}
        }}
    }}
}}"""
        assert "    }\n}" in content
        content = content.replace("    }\n}", future_mig)
        with open(app_db, "w") as f:
            f.write(content)

        with open(db_mod, "r") as f:
            m_content = f.read()
        last_mig_ref = f"AppDatabase.MIGRATION_{cur_ver - 1}_{cur_ver}"
        assert last_mig_ref in m_content
        m_content = m_content.replace(
            last_mig_ref,
            f"{last_mig_ref},\n            AppDatabase.{next_mig_name}"
        )
        with open(db_mod, "w") as f:
            f.write(m_content)

        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, f"M9 (future v{next_ver} with erroneous migration) must fail, but passed!"
        print(f"✅ M9 (Future v{next_ver} with erroneous migration DDL): CAUGHT (exit != 0)")

        # 11. M10: Unexpected extra column without schema update (W2)
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        mig_7_8_target = 'db.execSQL("ALTER TABLE pending_actions ADD COLUMN isDeadLetter INTEGER NOT NULL DEFAULT 0")'
        assert mig_7_8_target in content
        extra_col_sql = mig_7_8_target + '\n                db.execSQL("ALTER TABLE pending_actions ADD COLUMN unexpected_extra_col TEXT")'
        content = content.replace(mig_7_8_target, extra_col_sql)
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M10 (unexpected extra column) must fail, but passed!"
        assert "unexpected columns" in stderr, f"M10 must report unexpected columns error, but got: {stderr}"
        print("✅ M10 (Unexpected extra column caught by reverse check W2): CAUGHT (exit != 0)")

        # 12. M11: Erroneous early migration MIGRATION_5_6 (W1)
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        m_5_6_target = 'CREATE TABLE IF NOT EXISTS pending_actions ('
        assert m_5_6_target in content
        content = content.replace(m_5_6_target, 'CREATE TABLE IF NOT EXISTS nonexistent_bad_tbl (')
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M11 (erroneous early migration MIGRATION_5_6) must fail, but passed!"
        print("✅ M11 (Erroneous early migration in chain caught W1): CAUGHT (exit != 0)")

        # 13. M12: Data loss during migration (e.g. DELETE FROM memos in MIGRATION_6_7) (W1 seed probe)
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        m_6_7_target = 'db.execSQL("ALTER TABLE todos ADD COLUMN isUrgent INTEGER NOT NULL DEFAULT 0")'
        assert m_6_7_target in content
        data_loss_sql = 'db.execSQL("DELETE FROM memos")\n                ' + m_6_7_target
        content = content.replace(m_6_7_target, data_loss_sql)
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M12 (data loss DELETE FROM memos) must fail, but passed!"
        assert "probe data lost/corrupted" in stderr, f"M12 must report probe data lost/corrupted, but got: {stderr}"
        print("✅ M12 (Data loss during migration caught by seed probe W1): CAUGHT (exit != 0)")

        # 14. M13: Post-build verification with valid matching hash (N2)
        setup_sandbox(temp_dir)
        import json as _json
        with open(os.path.join(temp_dir, "schemas", f"{cur_ver}.json"), "r", encoding="utf-8") as f:
            cur_identity_hash = _json.load(f)["database"]["identityHash"]
        setup_mock_ksp(temp_dir, variant="release", identity_hash=cur_identity_hash)
        code, stdout, stderr = run_gate(temp_dir, extra_args=["--post-build", "release"])
        assert code == 0, f"M13 (post-build valid hash) must pass, but got {code}! Stderr: {stderr}"
        print("✅ M13 (Post-build valid matching hash): PASSED (exit 0)")

        # 15. M14: Post-build verification with tampered hash (N2)
        setup_sandbox(temp_dir)
        setup_mock_ksp(temp_dir, variant="release", identity_hash="00000000000000000000000000000000")
        code, stdout, stderr = run_gate(temp_dir, extra_args=["--post-build", "release"])
        assert code != 0, "M14 (post-build tampered hash) must fail, but passed!"
        assert "identityHash mismatch" in stderr, f"M14 must report mismatch, but got: {stderr}"
        print("✅ M14 (Post-build tampered hash): CAUGHT (exit != 0)")

        # 16. M15: Post-build verification with missing variant directory (N2)
        setup_sandbox(temp_dir)
        code, stdout, stderr = run_gate(temp_dir, extra_args=["--post-build", "nonexistent_variant"])
        assert code != 0, "M15 (post-build missing variant dir) must fail, but passed!"
        assert "not found" in stderr, f"M15 must report not found, but got: {stderr}"
        print("✅ M15 (Post-build missing variant directory): CAUGHT (exit != 0)")

        # 17. M16: Index mismatch / unexpected index (N1)
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        m_6_7_target = 'db.execSQL("ALTER TABLE todos ADD COLUMN isUrgent INTEGER NOT NULL DEFAULT 0")'
        assert m_6_7_target in content
        extra_idx_sql = m_6_7_target + '\n                db.execSQL("CREATE INDEX idx_todos_due ON todos(dueDate)")'
        content = content.replace(m_6_7_target, extra_idx_sql)
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M16 (unexpected index) must fail, but passed!"
        assert "unexpected indices" in stderr, f"M16 must report unexpected indices, but got: {stderr}"
        print("✅ M16 (Unexpected index caught by N1): CAUGHT (exit != 0)")

        # 18. M17: Data loss during table rebuild (INSERT ... SELECT WHERE 0) (W1-b)
        setup_sandbox(temp_dir)
        with open(app_db, "r") as f:
            content = f.read()
        m_8_9_insert = "FROM `pending_actions`"
        assert m_8_9_insert in content
        content = content.replace(m_8_9_insert, "FROM `pending_actions` WHERE 0")
        with open(app_db, "w") as f:
            f.write(content)
        code, stdout, stderr = run_gate(temp_dir)
        assert code != 0, "M17 (rebuild data loss WHERE 0) must fail, but passed!"
        assert "probe data lost/corrupted" in stderr or "PendingAction rebuild data corrupted" in stderr or "Data corrupted or lost" in stderr, f"M17 must report corrupted/lost data, but got: {stderr}"
        print("✅ M17 (Rebuild data loss WHERE 0 caught by W1-b probe): CAUGHT (exit != 0)")

    print("==================================================")
    print("🎉 ALL 17 MUTATION TESTS PASSED! Migration gate is 100% resilient.")
    print("==================================================")

if __name__ == "__main__":
    try:
        test_mutations()
    except Exception as e:
        print(f"❌ MUTATION SELFTEST FAILED: {e}", file=sys.stderr)
        sys.exit(1)
