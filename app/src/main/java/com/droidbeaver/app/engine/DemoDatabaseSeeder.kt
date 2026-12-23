package com.droidbeaver.app.engine

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

object DemoDatabaseSeeder {
    private const val DEMO_FILE_NAME = "demo_shop.db"

    fun ensureDemoDatabase(context: Context): File {
        val dbDir = File(context.filesDir, "databases")
        if (!dbDir.exists()) dbDir.mkdirs()
        val dbFile = File(dbDir, DEMO_FILE_NAME)
        if (dbFile.exists() && dbFile.length() > 0) {
            return dbFile
        }

        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            db.execSQL("PRAGMA foreign_keys = ON;")

            db.execSQL(
                """
                CREATE TABLE users (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    full_name TEXT NOT NULL,
                    email TEXT NOT NULL UNIQUE,
                    role TEXT NOT NULL DEFAULT 'customer',
                    city TEXT,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                );
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE categories (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL UNIQUE,
                    description TEXT
                );
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE products (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    category_id INTEGER NOT NULL,
                    sku TEXT NOT NULL UNIQUE,
                    title TEXT NOT NULL,
                    price REAL NOT NULL,
                    stock INTEGER NOT NULL DEFAULT 0,
                    active INTEGER NOT NULL DEFAULT 1,
                    FOREIGN KEY (category_id) REFERENCES categories(id)
                );
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE orders (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    user_id INTEGER NOT NULL,
                    status TEXT NOT NULL DEFAULT 'new',
                    total_amount REAL NOT NULL DEFAULT 0,
                    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    FOREIGN KEY (user_id) REFERENCES users(id)
                );
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE order_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    order_id INTEGER NOT NULL,
                    product_id INTEGER NOT NULL,
                    quantity INTEGER NOT NULL DEFAULT 1,
                    unit_price REAL NOT NULL,
                    FOREIGN KEY (order_id) REFERENCES orders(id),
                    FOREIGN KEY (product_id) REFERENCES products(id)
                );
                """.trimIndent()
            )

            db.execSQL("CREATE INDEX idx_products_category ON products(category_id);")
            db.execSQL("CREATE INDEX idx_orders_user ON orders(user_id);")
            db.execSQL("CREATE INDEX idx_order_items_order ON order_items(order_id);")

            db.execSQL(
                """
                CREATE VIEW v_order_summary AS
                SELECT
                    o.id AS order_id,
                    u.full_name AS customer,
                    u.city,
                    o.status,
                    COUNT(oi.id) AS items_count,
                    o.total_amount,
                    o.created_at
                FROM orders o
                JOIN users u ON u.id = o.user_id
                LEFT JOIN order_items oi ON oi.order_id = o.id
                GROUP BY o.id;
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT INTO users (full_name, email, role, city) VALUES
                ('Алексей Смирнов', 'alex@example.com', 'admin', 'Москва'),
                ('Мария Иванова', 'maria@example.com', 'customer', 'Санкт-Петербург'),
                ('Дмитрий Волков', 'dmitry@example.com', 'customer', 'Казань'),
                ('Елена Соколова', 'elena@example.com', 'manager', 'Алматы'),
                ('Сергей Кузнецов', 'sergey@example.com', 'customer', 'Новосибирск');
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT INTO categories (name, description) VALUES
                ('Смартфоны', 'Флагманские и бюджетные телефоны'),
                ('Ноутбуки', 'Рабочие станции и ультрабуки'),
                ('Аксессуары', 'Кабели, зарядки, чехлы и гарнитуры');
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT INTO products (category_id, sku, title, price, stock, active) VALUES
                (1, 'PHN-001', 'Pixel 9 Pro', 999.00, 14, 1),
                (1, 'PHN-002', 'Galaxy S25', 899.50, 22, 1),
                (2, 'LAP-001', 'ThinkPad X1 Carbon', 1750.00, 6, 1),
                (2, 'LAP-002', 'MacBook Air M4', 1299.00, 11, 1),
                (3, 'ACC-001', 'USB-C GaN 100W Charger', 59.90, 48, 1),
                (3, 'ACC-002', 'Mechanical Keyboard 75%', 139.00, 19, 1);
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT INTO orders (user_id, status, total_amount) VALUES
                (2, 'paid', 1058.90),
                (3, 'shipped', 1750.00),
                (5, 'new', 1038.50),
                (2, 'delivered', 139.00);
                """.trimIndent()
            )

            db.execSQL(
                """
                INSERT INTO order_items (order_id, product_id, quantity, unit_price) VALUES
                (1, 1, 1, 999.00),
                (1, 5, 1, 59.90),
                (2, 3, 1, 1750.00),
                (3, 2, 1, 899.50),
                (3, 6, 1, 139.00),
                (4, 6, 1, 139.00);
                """.trimIndent()
            )
        } finally {
            db.close()
        }
        return dbFile
    }

    fun createEmptyDatabase(context: Context, rawName: String): File {
        val dbDir = File(context.filesDir, "databases")
        if (!dbDir.exists()) dbDir.mkdirs()
        val safeName = rawName.trim().replace(Regex("[^\\p{L}\\p{N}_\\-.]"), "_").ifBlank { "database" }
        val fileName = if (safeName.endsWith(".db") || safeName.endsWith(".sqlite")) safeName else "$safeName.db"
        var file = File(dbDir, fileName)
        if (file.exists()) {
            val dotIdx = fileName.lastIndexOf('.')
            val base = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
            val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
            var counter = 2
            while (file.exists()) {
                file = File(dbDir, "${base}_${counter}$ext")
                counter++
            }
        }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.close()
        return file
    }
}
