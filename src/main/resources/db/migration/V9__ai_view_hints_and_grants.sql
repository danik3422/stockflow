-- AI module: say how products are identified. Without this the model filtered on sku = 'Packing tape'
-- (a product name), which made a fifth of the evaluation questions fail.

COMMENT ON COLUMN ai.products.sku IS 'Product code such as PALLET-EU. People name products by products.name, never by code';
COMMENT ON COLUMN ai.products.name IS 'Product name such as Euro pallet or Packing tape; filter by this when a question names a product';

COMMENT ON COLUMN ai.order_lines.sku IS 'Product code; join ai.products on sku to filter or show by product name';
COMMENT ON COLUMN ai.daily_sales.sku IS 'Product code; join ai.products on sku to filter or show by product name';
COMMENT ON COLUMN ai.stock_movements.sku IS 'Product code; join ai.products on sku to filter or show by product name';

-- Views added by later migrations become readable by the reader role without a separate GRANT.
-- (Default privileges apply to objects created by the role running this migration: the app's owner.)
ALTER DEFAULT PRIVILEGES IN SCHEMA ai GRANT SELECT ON TABLES TO stockflow_ai_reader;

-- How many SQL attempts a question took (1 + repairs), to see how often the model needs a second try.
ALTER TABLE ai_question ADD COLUMN attempts INT NOT NULL DEFAULT 1;

-- Security review: generated SQL could undo "SET LOCAL ROLE" with set_config('role', 'none', true) and
-- then act as the application's own login (dynamic SQL via query_to_xml). So the reader no longer
-- borrows the application's connection: it logs in as itself through its own small connection pool,
-- and there is no other role to switch back to. The password comes from stockflow.ai.reader.password.
REVOKE stockflow_ai_reader FROM CURRENT_USER;
ALTER ROLE stockflow_ai_reader WITH LOGIN PASSWORD '${ai_reader_password}'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS;

-- Defaults for every reader session; the application also sets the timeout per query.
ALTER ROLE stockflow_ai_reader SET search_path = ai;
ALTER ROLE stockflow_ai_reader SET statement_timeout = '5s';
ALTER ROLE stockflow_ai_reader SET idle_in_transaction_session_timeout = '10s';
ALTER ROLE stockflow_ai_reader SET work_mem = '16MB';

-- The role may have existed before (roles are shared by all databases): make sure it holds nothing extra.
DO
$$
    BEGIN
        IF EXISTS (SELECT FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.member
                    WHERE r.rolname = 'stockflow_ai_reader') THEN
            RAISE EXCEPTION 'stockflow_ai_reader must not be a member of any role';
        END IF;
    END
$$;
