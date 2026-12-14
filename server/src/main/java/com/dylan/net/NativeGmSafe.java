package com.dylan.net;

import java.sql.Connection;
import java.sql.SQLException;

/** 原生 GM 写操作的公共事务入口。 */
final class NativeGmSafe {
    private NativeGmSafe() {
    }

    static <T> T transaction(GatewayData data,
                             java.util.function.Function<Connection, T> body) throws SQLException {
        try (Connection c = data.open()) {
            c.setAutoCommit(false);
            try {
                T result = body.apply(c);
                c.commit();
                return result;
            } catch (RuntimeException | SQLException e) {
                try {
                    c.rollback();
                } catch (SQLException ignored) {
                }
                throw e;
            }
        }
    }
}
