/** Keep global account IDs stable while moving login-name uniqueness into each tenant. */
export function migrateTenantLogins(db) {
  db.exec(`
    CREATE TABLE users_v5 (id TEXT PRIMARY KEY, username TEXT NOT NULL, password_hash TEXT NOT NULL, disabled INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, role TEXT NOT NULL DEFAULT 'user' CHECK(role IN ('user','superadmin')));
    INSERT INTO users_v5 SELECT id,username,password_hash,disabled,created_at,role FROM users;
    DROP TABLE users;
    ALTER TABLE users_v5 RENAME TO users;
    CREATE UNIQUE INDEX users_single_superadmin ON users(role) WHERE role='superadmin';
    CREATE INDEX users_username ON users(username);
    ALTER TABLE memberships ADD COLUMN login_name TEXT NOT NULL DEFAULT '' COLLATE NOCASE;
    UPDATE memberships SET login_name=(SELECT username FROM users WHERE id=memberships.user_id);
    CREATE UNIQUE INDEX memberships_login ON memberships(tenant_id,login_name);
    PRAGMA user_version = 5;
  `)
}
