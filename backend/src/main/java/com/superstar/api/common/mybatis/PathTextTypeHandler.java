package com.superstar.api.common.mybatis;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.nio.file.Path;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Path ↔ 数据库里的文本。
 *
 * 为什么需要它：`Job.workDir` 的类型是 `java.nio.file.Path`（任务私有目录），
 * 而 `work_dir` 列是 TEXT。没有这个处理器，MyBatis 读出来是 String，
 * 往 record 构造器里塞会直接报 `Cannot cast java.lang.String to java.nio.file.Path`
 * （这就是换 MyBatis 时踩到的第一个运行期错误）。
 */
@MappedTypes(Path.class)
public class PathTextTypeHandler extends BaseTypeHandler<Path> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int index, Path value, JdbcType jdbcType)
            throws SQLException {
        ps.setString(index, value.toString());
    }

    @Override
    public Path getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName));
    }

    @Override
    public Path getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex));
    }

    @Override
    public Path getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parse(cs.getString(columnIndex));
    }

    private static Path parse(String text) {
        return text == null || text.isBlank() ? null : Path.of(text);
    }
}
