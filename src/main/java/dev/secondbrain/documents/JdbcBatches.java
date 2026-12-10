package dev.secondbrain.documents;

import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/**
 * Inserts a whole list in one JDBC batch. Spring Framework 7.1 deprecates the batch-size overload
 * of {@code batchUpdate} and its {@code ParameterizedPreparedStatementSetter}, because modern
 * databases no longer limit the batch size.
 */
final class JdbcBatches {
    private JdbcBatches() {}

    /** Sets one row's parameters on the statement. */
    @FunctionalInterface
    interface RowSetter<T> {
        void setValues(PreparedStatement statement, T row) throws SQLException;
    }

    static <T> void insertAll(JdbcTemplate jdbc, String sql, List<T> rows, RowSetter<T> setter) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.batchUpdate(
                sql,
                new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement statement, int index)
                            throws SQLException {
                        setter.setValues(statement, rows.get(index));
                    }

                    @Override
                    public int getBatchSize() {
                        return rows.size();
                    }
                });
    }
}
