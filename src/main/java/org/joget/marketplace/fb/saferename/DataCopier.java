package org.joget.marketplace.fb.saferename;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Copies a field's values from its old column to its new one, in batches inside one transaction. The old column
 * is never dropped. Table and column names are checked before they reach SQL.
 *
 * Batches are ranges of the id column, so each batch is one UPDATE. Rows already copied are skipped, so a copy that
 * is run again only does what is left.
 */
public final class DataCopier {

    /** Rows per UPDATE. */
    public static final int BATCH_SIZE = 5000;

    private static final List<String> SIZED_TYPES = Arrays.asList(
            "VARCHAR", "CHAR", "NVARCHAR", "NCHAR", "VARCHAR2", "NVARCHAR2", "VARBINARY", "BINARY");

    private DataCopier() {
    }

    /** What a copy will or did do. */
    public static final class Result {
        public final long withOldValue;
        public final long alreadyInNewColumn;
        public final boolean newColumnExists;
        public final long copied;

        Result(long withOldValue, long alreadyInNewColumn, boolean newColumnExists, long copied) {
            this.withOldValue = withOldValue;
            this.alreadyInNewColumn = alreadyInNewColumn;
            this.newColumnExists = newColumnExists;
            this.copied = copied;
        }
    }

    /** How the data stands before a rename: rows with a value in the old column, and anything in the new one. */
    public static Result check(Connection conn, String table, String oldColumn, String newColumn) throws SQLException {
        requireNames(table, oldColumn, newColumn);
        String oldActual = actualColumn(conn, table, oldColumn);
        if (oldActual == null) {
            throw new SQLException("The column " + oldColumn + " was not found on " + table + ".");
        }
        String newActual = actualColumn(conn, table, newColumn);
        long withOld = count(conn, "SELECT COUNT(*) FROM " + table + " WHERE " + oldColumn + " IS NOT NULL");
        long inNew = newActual == null ? 0
                : count(conn, "SELECT COUNT(*) FROM " + table + " WHERE " + newColumn + " IS NOT NULL");
        return new Result(withOld, inNew, newActual != null, 0);
    }

    /**
     * Copies the values. The new column is added first if it's missing. The copy runs in one transaction, and rolls
     * back if any batch fails or a check finds a value that didn't copy.
     */
    public static Result copy(Connection conn, String table, String oldColumn, String newColumn) throws SQLException {
        requireNames(table, oldColumn, newColumn);
        boolean wasAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            String oldActual = actualColumn(conn, table, oldColumn);
            if (oldActual == null) {
                throw new SQLException("The column " + oldColumn + " was not found on " + table + ".");
            }
            if (actualColumn(conn, table, newColumn) == null) {
                addColumn(conn, table, oldColumn, newColumn);
            }
            long copied = 0;
            String lower = null;
            while (true) {
                List<String> ids = nextIds(conn, table, lower);
                if (ids.isEmpty()) {
                    break;
                }
                String upper = ids.get(ids.size() - 1);
                copied += updateRange(conn, table, oldColumn, newColumn, lower, upper);
                lower = upper;
            }
            // Every row with an old value now has a new one. Later edits to either column are not a failure.
            long missing = count(conn, "SELECT COUNT(*) FROM " + table + " WHERE " + oldColumn + " IS NOT NULL"
                    + " AND " + newColumn + " IS NULL");
            if (missing != 0) {
                throw new SQLException(missing + " values did not copy to " + newColumn + ". Nothing was changed.");
            }
            conn.commit();
            return new Result(count(conn, "SELECT COUNT(*) FROM " + table + " WHERE " + oldColumn + " IS NOT NULL"),
                    copied, true, copied);
        } catch (SQLException | RuntimeException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(wasAutoCommit);
        }
    }

    /** The next page of ids after the lower bound (or from the start), in order. */
    static List<String> nextIds(Connection conn, String table, String lower) throws SQLException {
        String sql = lower == null
                ? "SELECT id FROM " + table + " WHERE id IS NOT NULL ORDER BY id"
                : "SELECT id FROM " + table + " WHERE id IS NOT NULL AND id > ? ORDER BY id";
        List<String> ids = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (lower != null) {
                ps.setString(1, lower);
            }
            ps.setMaxRows(BATCH_SIZE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getString(1));
                }
            }
        }
        return ids;
    }

    /** One UPDATE for ids in (lower, upper]. Rows that already hold the value are left alone. */
    static long updateRange(Connection conn, String table, String oldColumn, String newColumn, String lower, String upper)
            throws SQLException {
        String sql = "UPDATE " + table + " SET " + newColumn + " = " + oldColumn
                + " WHERE " + (lower == null ? "" : "id > ? AND ") + "id <= ?"
                + " AND " + oldColumn + " IS NOT NULL AND " + newColumn + " IS NULL";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int at = 1;
            if (lower != null) {
                ps.setString(at++, lower);
            }
            ps.setString(at, upper);
            return ps.executeUpdate();
        }
    }

    /** Adds the new column with the old column's type. */
    static void addColumn(Connection conn, String table, String oldColumn, String newColumn) throws SQLException {
        ColumnType type = columnType(conn, table, oldColumn);
        String definition = type.sqlType();
        String product = conn.getMetaData().getDatabaseProductName();
        String sql;
        if (product.contains("Oracle")) {
            sql = "ALTER TABLE " + table + " ADD (" + newColumn + " " + definition + ")";
        } else if (product.contains("SQL Server")) {
            sql = "ALTER TABLE " + table + " ADD " + newColumn + " " + definition;
        } else {
            sql = "ALTER TABLE " + table + " ADD COLUMN " + newColumn + " " + definition;
        }
        try (Statement st = conn.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    /** A column's type as the database reports it. */
    static final class ColumnType {
        final String name;
        final int size;

        ColumnType(String name, int size) {
            this.name = name;
            this.size = size;
        }

        String sqlType() {
            return size > 0 && SIZED_TYPES.contains(name.toUpperCase()) ? name + "(" + size + ")" : name;
        }
    }

    static ColumnType columnType(Connection conn, String table, String column) throws SQLException {
        String[] found = findColumn(conn, table, column);
        if (found == null) {
            throw new SQLException("The column " + column + " was not found on " + table + ".");
        }
        return new ColumnType(found[1], found[2].isEmpty() ? 0 : Integer.parseInt(found[2]));
    }

    /** The column's name as the database stores it (some databases fold case), or null when absent. */
    static String actualColumn(Connection conn, String table, String column) throws SQLException {
        String[] found = findColumn(conn, table, column);
        return found == null ? null : found[0];
    }

    /** {name, type, size} of a column as the database stores it, or null when the column is absent. */
    static String[] findColumn(Connection conn, String table, String column) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        for (String t : caseVariants(table)) {
            for (String c : caseVariants(column)) {
                try (ResultSet rs = meta.getColumns(conn.getCatalog(), null, t, c)) {
                    if (rs.next()) {
                        return new String[]{rs.getString("COLUMN_NAME"), rs.getString("TYPE_NAME"),
                            String.valueOf(rs.getInt("COLUMN_SIZE"))};
                    }
                }
            }
        }
        return null;
    }

    private static List<String> caseVariants(String name) {
        return Arrays.asList(name, name.toUpperCase(), name.toLowerCase());
    }

    static long count(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static void requireNames(String table, String oldColumn, String newColumn) {
        for (String name : Arrays.asList(table, oldColumn, newColumn)) {
            if (!IdRules.isSqlIdentifier(name)) {
                throw new IllegalArgumentException("Not a safe table or column name: " + name);
            }
        }
    }
}
