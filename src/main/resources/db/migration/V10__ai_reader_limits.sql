-- The reader login needs no more connections than its pool (ai.reader.pool-size, 2 by default).
-- Anyone who learns its password still gets a read-only view of the AI schema, and only a few sessions.
ALTER ROLE stockflow_ai_reader CONNECTION LIMIT 4;

-- V9 checks the reader is a member of no role. A role that existed before V8 could also own objects
-- or hold grants given to it directly; refuse to continue if it does.
DO $$
DECLARE
    reader oid := 'stockflow_ai_reader'::regrole;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_class WHERE relowner = reader)
       OR EXISTS (SELECT 1 FROM pg_proc WHERE proowner = reader)
       OR EXISTS (SELECT 1 FROM pg_namespace WHERE nspowner = reader)
       OR EXISTS (SELECT 1 FROM pg_type WHERE typowner = reader) THEN
        RAISE EXCEPTION 'stockflow_ai_reader must not own database objects';
    END IF;

    IF EXISTS (SELECT 1
                 FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname NOT IN ('ai', 'pg_catalog', 'information_schema')
                  AND n.nspname NOT LIKE 'pg\_toast%' AND n.nspname NOT LIKE 'pg\_temp%'
                  AND c.relkind IN ('r', 'v', 'm', 'p', 'f')
                  AND has_table_privilege(reader, c.oid, 'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER')) THEN
        RAISE EXCEPTION 'stockflow_ai_reader must not have privileges on tables outside schema ai';
    END IF;

    IF EXISTS (SELECT 1 FROM pg_namespace WHERE has_schema_privilege(reader, oid, 'CREATE')) THEN
        RAISE EXCEPTION 'stockflow_ai_reader must not be able to create objects';
    END IF;
END
$$;
