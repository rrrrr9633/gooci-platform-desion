-- M5 (D1): one shared, unprivileged runtime login role per target database, used by the trusted runtime process for
-- every application environment on that database. It owns nothing; each transaction switches to the application's
-- runtime role with SET LOCAL ROLE, so PostgreSQL still enforces the application's schema usage and column grants.
-- Application runtime roles become NOLOGIN and their generated passwords are retired. Workers receive no credential.
CREATE TABLE data_executors (
    host varchar(253) NOT NULL,
    port integer NOT NULL CHECK (port BETWEEN 1 AND 65535),
    database_name varchar(63) NOT NULL,
    role_name varchar(63) NOT NULL,
    secret_ciphertext text NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'READY')),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (host, port, database_name)
);

-- True once the binding's runtime role is granted to the shared login role (SET only, no inheritance) and set NOLOGIN.
ALTER TABLE data_bindings ADD COLUMN executor_ready boolean NOT NULL DEFAULT false;
