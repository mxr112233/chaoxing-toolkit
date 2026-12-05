package com.superstar.api.common.mybatis;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * List&lt;String&gt; ↔ 逗号分隔的文本。
 *
 * 为什么需要它：任务表的 `course_list` 存的是一串课程 id（`268741619,268741620`），
 * 而 `Job.courseList` 是 List&lt;String&gt;。改造前由仓储里的 splitCourses 手工拆；
 * 换成 MyBatis 后是自动映射，没有处理器就会"列是 String、字段是 List"直接报错。
 *
 * 空串 → 空列表（不是含一个空串的列表），这样"没选课程"和"选了空课程"不会混淆。
 */
@MappedTypes(List.class)
public class CommaSeparatedListTypeHandler extends BaseTypeHandler<List<String>> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int index, List<String> value, JdbcType jdbcType)
            throws SQLException {
        ps.setString(index, String.join(",", value));
    }

    @Override
    public List<String> getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return split(rs.getString(columnName));
    }

    @Override
    public List<String> getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return split(rs.getString(columnIndex));
    }

    @Override
    public List<String> getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return split(cs.getString(columnIndex));
    }

    private static List<String> split(String text) {
        if (text == null || text.isBlank()) {
            return new ArrayList<>();
        }
        return new ArrayList<>(Arrays.stream(text.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList());
    }
}
