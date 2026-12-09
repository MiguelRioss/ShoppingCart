package db.postgres

/**
 * Creates the database tables required by the application.
 */
class PostgresSchema(
    private val database: Database
) {
    fun migrate() {
        database.getConnection().use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS orders (
                        id UUID PRIMARY KEY,
                        checkout_session_id TEXT NOT NULL UNIQUE,
                        user_id UUID,
                        status TEXT NOT NULL DEFAULT 'PENDING_PAYMENT'
                            CHECK (status IN ('PENDING_PAYMENT', 'PAID', 'PAYMENT_FAILED', 'EXPIRED')),
                        snapshot JSONB NOT NULL,
                        payment_id TEXT,
                        amount_paid_minor BIGINT,
                        paid_currency TEXT,
                        created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        paid_at TIMESTAMPTZ
                    )
                """.trimIndent())
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS orders_user_id_idx ON orders(user_id)")
                statement.executeUpdate("CREATE SEQUENCE IF NOT EXISTS order_invoice_number_seq")
                statement.executeUpdate("CREATE SEQUENCE IF NOT EXISTS order_purchase_number_seq")
                statement.executeUpdate("ALTER TABLE orders ADD COLUMN IF NOT EXISTS invoice_number BIGINT")
                statement.executeUpdate("ALTER TABLE orders ADD COLUMN IF NOT EXISTS purchase_order_number BIGINT")
                statement.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS orders_invoice_number_idx ON orders(invoice_number)")
                statement.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS orders_purchase_order_number_idx ON orders(purchase_order_number)")
                statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS shipment_bookings (
                        checkout_session_id TEXT NOT NULL REFERENCES orders(checkout_session_id) ON DELETE CASCADE,
                        origin_key TEXT NOT NULL,
                        status TEXT NOT NULL CHECK (status IN ('BOOKING', 'BOOKED', 'NEEDS_REVIEW')),
                        booking JSONB,
                        error_message TEXT,
                        created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (checkout_session_id, origin_key)
                    )
                """.trimIndent())
                statement.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS users (
                        id UUID PRIMARY KEY,
                        email TEXT NOT NULL UNIQUE,
                        password_hash TEXT NOT NULL,
                        created_at TIMESTAMP NOT NULL,
                        first_name TEXT,
                        last_name TEXT,
                        phone TEXT,
                        customer_type TEXT,
                        delivery_company TEXT,
                        delivery_address_line1 TEXT,
                        delivery_address_line2 TEXT,
                        delivery_town_or_city TEXT,
                        delivery_postcode TEXT,
                        delivery_country TEXT,
                        same_as_delivery_address BOOLEAN NOT NULL DEFAULT TRUE,
                        invoice_company TEXT,
                        invoice_address_line1 TEXT,
                        invoice_address_line2 TEXT,
                        invoice_town_or_city TEXT,
                        invoice_postcode TEXT,
                        invoice_country TEXT,
                        vat_number TEXT,
                        project_notes TEXT
                    )
                    """.trimIndent()
                )
                addColumnIfMissing(statement, "users", "first_name", "TEXT")
                addColumnIfMissing(statement, "users", "last_name", "TEXT")
                addColumnIfMissing(statement, "users", "phone", "TEXT")
                addColumnIfMissing(statement, "users", "customer_type", "TEXT")
                addColumnIfMissing(statement, "users", "delivery_company", "TEXT")
                addColumnIfMissing(statement, "users", "delivery_address_line1", "TEXT")
                addColumnIfMissing(statement, "users", "delivery_address_line2", "TEXT")
                addColumnIfMissing(statement, "users", "delivery_town_or_city", "TEXT")
                addColumnIfMissing(statement, "users", "delivery_postcode", "TEXT")
                addColumnIfMissing(statement, "users", "delivery_country", "TEXT")
                addColumnIfMissing(statement, "users", "same_as_delivery_address", "BOOLEAN NOT NULL DEFAULT TRUE")
                addColumnIfMissing(statement, "users", "invoice_company", "TEXT")
                addColumnIfMissing(statement, "users", "invoice_address_line1", "TEXT")
                addColumnIfMissing(statement, "users", "invoice_address_line2", "TEXT")
                addColumnIfMissing(statement, "users", "invoice_town_or_city", "TEXT")
                addColumnIfMissing(statement, "users", "invoice_postcode", "TEXT")
                addColumnIfMissing(statement, "users", "invoice_country", "TEXT")
                addColumnIfMissing(statement, "users", "vat_number", "TEXT")
                addColumnIfMissing(statement, "users", "vat_verification_status", "TEXT")
                addColumnIfMissing(statement, "users", "vat_verified_at", "TIMESTAMPTZ")
                addColumnIfMissing(statement, "users", "project_notes", "TEXT")
                statement.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS auth_tokens (
                        token TEXT PRIMARY KEY,
                        user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        expires_at TIMESTAMP NOT NULL
                    )
                    """.trimIndent()
                )
                statement.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS shopping_carts (
                        id UUID PRIMARY KEY,
                        user_id UUID REFERENCES users(id) ON DELETE CASCADE,
                        session_id TEXT,
                        date_time TIMESTAMP NOT NULL
                    )
                    """.trimIndent()
                )
                statement.executeUpdate("ALTER TABLE shopping_carts DROP CONSTRAINT IF EXISTS shopping_carts_user_id_key")
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS shopping_carts_user_id_idx ON shopping_carts(user_id)")
                addColumnIfMissing(statement, "shopping_carts", "session_id", "TEXT")
                statement.executeUpdate("ALTER TABLE shopping_carts ALTER COLUMN user_id DROP NOT NULL")
                statement.executeUpdate(
                    """
                    CREATE TABLE IF NOT EXISTS shopping_cart_products (
                        cart_id UUID NOT NULL REFERENCES shopping_carts(id) ON DELETE CASCADE,
                        product_id BIGINT NOT NULL,
                        square_meters DOUBLE PRECISION,
                        amount_boxes INTEGER,
                        total_price_per_product NUMERIC(12, 2) NOT NULL,
                        is_sample BOOLEAN NOT NULL DEFAULT FALSE,
                        sample_units INTEGER,
                        PRIMARY KEY (cart_id, product_id, is_sample)
                    )
                    """.trimIndent()
                )
                addColumnIfMissing(
                    statement,
                    "shopping_cart_products",
                    "is_sample",
                    "BOOLEAN NOT NULL DEFAULT FALSE"
                )
                addColumnIfMissing(
                    statement,
                    "shopping_cart_products",
                    "sample_units",
                    "INTEGER"
                )
                statement.executeUpdate(
                    "ALTER TABLE shopping_cart_products ALTER COLUMN square_meters DROP NOT NULL"
                )
                statement.executeUpdate(
                    "ALTER TABLE shopping_cart_products ALTER COLUMN amount_boxes DROP NOT NULL"
                )
                statement.executeUpdate(
                    """
                    DO ${'$'}migration${'$'}
                    DECLARE
                        current_primary_key TEXT;
                    BEGIN
                        SELECT pg_get_constraintdef(oid)
                        INTO current_primary_key
                        FROM pg_constraint
                        WHERE conrelid = 'shopping_cart_products'::regclass
                          AND contype = 'p';

                        IF current_primary_key IS DISTINCT FROM
                           'PRIMARY KEY (cart_id, product_id, is_sample)' THEN
                            IF current_primary_key IS NOT NULL THEN
                                ALTER TABLE shopping_cart_products
                                    DROP CONSTRAINT shopping_cart_products_pkey;
                            END IF;

                            ALTER TABLE shopping_cart_products
                                ADD PRIMARY KEY (cart_id, product_id, is_sample);
                        END IF;
                    END;
                    ${'$'}migration${'$'}
                    """.trimIndent()
                )
            }
        }
    }

    private fun addColumnIfMissing(statement: java.sql.Statement, table: String, column: String, type: String) {
        statement.executeUpdate("ALTER TABLE $table ADD COLUMN IF NOT EXISTS $column $type")
    }
}
