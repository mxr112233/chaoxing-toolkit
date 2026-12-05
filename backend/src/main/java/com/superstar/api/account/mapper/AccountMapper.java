package com.superstar.api.account.mapper;

import com.superstar.api.account.Account;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 账号表的数据访问。**项目里所有碰 account 表的 SQL 都在这个接口里**（D34）。
 *
 * 几条使用约定：
 * - SQL 直接写在这里（注解 + 文本块），不另放 XML：这个项目的 SQL 都很短，多一个文件反而难找。
 * - 方法名与改造前的 AccountRepository 保持一致，调用方只换了类型，不用记新名字。
 * - 类里带 {@code default} 的方法是把"两步 SQL"合成一次调用的便捷方法（例如插入后取自增 id）。
 * - **这里不做任何业务判断**：能不能删、要不要查重，都是 AccountService 的事。
 */
@Mapper
public interface AccountMapper {

    /** 列清单写一处，避免各方法里抄错。注意是数据库列名（下划线），由配置转成驼峰。 */
    String COLUMNS = "id, name, username, password, enabled, created_at, last_used_at";

    /** 全量列表，按添加时间倒序（新加的排前面）。 */
    @Select("SELECT " + COLUMNS + " FROM account ORDER BY id DESC")
    List<Account> findAll();

    /** 按 id 查一行；查不到返回空 Optional，不返回 null。 */
    @Select("SELECT " + COLUMNS + " FROM account WHERE id = #{id}")
    Optional<Account> findById(@Param("id") long id);

    /** 这个学习通账号有没有存过（查重靠它）。 */
    @Select("SELECT COUNT(*) FROM account WHERE username = #{username}")
    int countByUsername(@Param("username") String username);

    /** 语义版查重，给业务层用起来更直白。 */
    default boolean existsByUsername(String username) {
        return countByUsername(username) > 0;
    }

    /** 插入一行。密码是明文（D35），这一层不做任何加工。 */
    @Insert("""
            INSERT INTO account (name, username, password, enabled, created_at)
            VALUES (#{name}, #{username}, #{password}, 1, #{createdAt})
            """)
    int insertRow(@Param("name") String name,
                  @Param("username") String username,
                  @Param("password") String password,
                  @Param("createdAt") Instant createdAt);

    /**
     * 刚插入那行的自增 id。
     * 为什么不用 `useGeneratedKeys`：那是给可变对象回填 id 用的，我们的 Account 是 record（不可变），回填不进去。
     * 连接池只有 1 条连接，所以"插完立刻读 last_insert_rowid()"一定读到自己那一行。
     */
    @Select("SELECT last_insert_rowid()")
    long lastInsertId();

    /** 插入并返回新 id。 */
    default long insert(String name, String username, String password, Instant createdAt) {
        insertRow(name, username, password, createdAt);
        return lastInsertId();
    }

    /** 改一行但**不动密码**（编辑界面不回显密码，空着提交是常态）。 */
    @Update("""
            UPDATE account SET name = #{name}, username = #{username}, enabled = #{enabled}
            WHERE id = #{id}
            """)
    int updateWithoutPassword(@Param("id") long id,
                              @Param("name") String name,
                              @Param("username") String username,
                              @Param("enabled") boolean enabled);

    /** 改一行并换密码（调用方保证 password 非空）。 */
    @Update("""
            UPDATE account SET name = #{name}, username = #{username}, password = #{password},
                               enabled = #{enabled}
            WHERE id = #{id}
            """)
    int updateWithPassword(@Param("id") long id,
                           @Param("name") String name,
                           @Param("username") String username,
                           @Param("password") String password,
                           @Param("enabled") boolean enabled);

    /** password 为 null 表示"密码不动"，其余字段照改。 */
    default void update(long id, String name, String username, String password, boolean enabled) {
        if (password == null) {
            updateWithoutPassword(id, name, username, enabled);
        } else {
            updateWithPassword(id, name, username, password, enabled);
        }
    }

    /** 删一行。返回影响行数（0 表示本来就没有）。 */
    @Delete("DELETE FROM account WHERE id = #{id}")
    int delete(@Param("id") long id);

    /** 记一下"最近用过"，只在真正起任务时调。 */
    @Update("UPDATE account SET last_used_at = #{when} WHERE id = #{id}")
    int touchLastUsed(@Param("id") long id, @Param("when") Instant when);

    /** 账号总数（总览页用）。 */
    @Select("SELECT COUNT(*) FROM account")
    int count();
}
