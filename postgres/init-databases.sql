-- Per-deployment databases so the recovery test deployments do not share app tables
-- (foo) or the Narayana JDBC object store table (jbosststxtable). Each WildFlyServer
-- points its datasources at ${POSTGRESQL_DATABASE}=<deployment-name>, which isolates
-- both the application data and the transaction log store. This is what makes the full
-- `mvn clean test` run pass: without it, one deployment's orphaned prepared transactions
-- and unrecoverable object-store rows poison the next deployment sharing the same DB.
--
-- Runs at first init via /docker-entrypoint-initdb.d (PGDATA is ephemeral, so it re-runs
-- on every fresh postgres pod). CREATE DATABASE cannot run in a transaction/DO block, so
-- use the psql \gexec idiom: generate the CREATE only when the database is absent.
SELECT 'CREATE DATABASE crashrecovery' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'crashrecovery')\gexec
SELECT 'CREATE DATABASE filestore'    WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'filestore')\gexec
SELECT 'CREATE DATABASE txstore'      WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'txstore')\gexec
