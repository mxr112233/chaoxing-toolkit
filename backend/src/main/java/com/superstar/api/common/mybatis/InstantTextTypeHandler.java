package com.superstar.api.common.mybatis;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;

/**
 * Instant ↔ 数据库里的 ISO-8601 文本。
 *
 * 为什么需要它：我们的时间列是 TEXT，存的是 `2026-12-05T03:51:00.62Z` 这种字符串（建表时就定了，
 * 好处是人眼能读、字符串比较即时间比较）。MyBatis 自带的 Instant 处理器走的是 JDBC TIMESTAMP，
 * 在 SQLite 上会来回转成毫秒数，时区一掺就错。所以自己写一个：读写都是纯文本。
 */
@MappedTypes(Instant.class)
public class InstantTextTypeHandler extends BaseTypeHandler<Instant> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int index, Instant value, JdbcType jdbcType)
            throws SQLException {
        ps.setString(index, value.toString());
    }

    @Override
    public Instant getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName));
    }

    @Override
    public Instant getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex));
    }

    @Override
    public Instant getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parse(cs.getString(columnIndex));
    }

    /** 空列返回 null（例如 lastUsedAt、startedAt），不要造一个假的时间。 */
    private static Instant parse(String text) {
        return text == null || text.isBlank() ? null : Instant.parse(text);
    }
}
