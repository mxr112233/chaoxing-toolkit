package com.superstar.api.job.mapper;

import com.superstar.api.job.Job;
import com.superstar.api.job.JobEvent;
import com.superstar.api.job.JobStatus;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 任务表 + 事件表的数据访问。**项目里所有碰 job / job_event 的 SQL 都在这个接口里**（D34）。
 *
 * 与改造前的 JobRepository 一一对应，方法名不变。唯一"变好看"的地方是
 * {@link #find} —— 以前用 Java 的 if 拼两段 SQL，现在交给 MyBatis 的 `<if>`，只有一条语句。
 *
 * 这里只负责存取；"能不能建任务、取消后怎么收场"这些判断在 JobService / JobQueue。
 */
@Mapper
public interface JobMapper {

    String COLUMNS = "id, account_id, status, course_list, options_json, progress, current_task, error, "
            + "work_dir, exit_code, created_at, started_at, finished_at";

    @Insert("""
            INSERT INTO job (id, account_id, status, course_list, options_json, progress, current_task,
                             error, work_dir, exit_code, created_at, started_at, finished_at)
            VALUES (#{id}, #{accountId}, #{status}, #{courseList}, #{optionsJson}, #{progress}, #{currentTask},
                    #{error}, #{workDir}, #{exitCode}, #{createdAt}, #{startedAt}, #{finishedAt})
            """)
    int insertRow(@Param("id") String id,
                  @Param("accountId") long accountId,
                  @Param("status") JobStatus status,
                  @Param("courseList") String courseList,
                  @Param("optionsJson") String optionsJson,
                  @Param("progress") int progress,
                  @Param("currentTask") String currentTask,
                  @Param("error") String error,
                  @Param("workDir") String workDir,
                  @Param("exitCode") Integer exitCode,
                  @Param("createdAt") Instant createdAt,
                  @Param("startedAt") Instant startedAt,
                  @Param("finishedAt") Instant finishedAt);

    /** 把领域对象拆成列写进去（课程列表在库里是逗号串）。 */
    default void insert(Job job) {
        insertRow(job.id(), job.accountId(), job.status(), String.join(",", job.courseList()),
                job.optionsJson(), job.progress(), job.currentTask(), job.error(),
                job.workDir().toString(), job.exitCode(), job.createdAt(), job.startedAt(), job.finishedAt());
    }

    @Select("SELECT " + COLUMNS + " FROM job WHERE id = #{id}")
    Optional<Job> findById(@Param("id") String id);

    /**
     * 列表查询。status 为 null 表示不过滤——这条以前是 Java 里的两段 SQL，
     * 现在用 `<where>`+`<if>` 一条搞定，加条件时只改 SQL，不用改 Java。
     */
    @Select("""
            <script>
            SELECT id, account_id, status, course_list, options_json, progress, current_task, error,
                   work_dir, exit_code, created_at, started_at, finished_at
            FROM job
            <where>
                <if test="status != null">status = #{status}</if>
            </where>
            ORDER BY created_at DESC LIMIT #{limit}
            </script>
            """)
    List<Job> find(@Param("status") JobStatus status, @Param("limit") int limit);

    /** 这个账号有没有还没结束的任务（同账号串行靠它）。 */
    @Select("SELECT COUNT(*) FROM job WHERE account_id = #{accountId} AND status IN ('QUEUED', 'RUNNING')")
    int countActiveJobs(@Param("accountId") long accountId);

    default boolean hasActiveJob(long accountId) {
        return countActiveJobs(accountId) > 0;
    }

    /**
     * QUEUED → RUNNING，**带条件**（CAS）：只有当前还是 QUEUED 才改得动。
     *
     * 为什么不是无条件 UPDATE：用户点取消和这里抢同一个任务时，取消会先把状态写成
     * CANCELLED，无条件 UPDATE 会把它覆回 RUNNING，任务就又"活"过来了。
     * 返回 0 = 这一行已经不是 QUEUED（被取消或被删），调用方应当放弃执行。
     */
    @Update("UPDATE job SET status = 'RUNNING', started_at = #{at}, progress = 0, error = NULL "
            + "WHERE id = #{id} AND status = 'QUEUED'")
    int markStarted(@Param("id") String id, @Param("at") Instant at);

    @Update("UPDATE job SET status = #{status}, finished_at = #{at}, exit_code = #{exitCode}, error = #{error} "
            + "WHERE id = #{id}")
    int markFinished(@Param("id") String id,
                     @Param("status") JobStatus status,
                     @Param("at") Instant at,
                     @Param("exitCode") Integer exitCode,
                     @Param("error") String error);

    @Update("UPDATE job SET progress = #{progress}, current_task = #{currentTask} WHERE id = #{id}")
    int updateProgress(@Param("id") String id,
                       @Param("progress") int progress,
                       @Param("currentTask") String currentTask);

    /** 服务重启时把上次没跑完的统一标失败。 */
    @Update("UPDATE job SET status = 'FAILED', error = #{reason}, finished_at = #{at} "
            + "WHERE status IN ('QUEUED', 'RUNNING')")
    int failAllActive(@Param("reason") String reason, @Param("at") Instant at);

    /**
     * 写一条事件。用 `INSERT OR IGNORE`：主键是 (job_id, seq)，
     * 回放和实时推送撞车时不会写出两行一样的记录。
     */
    @Insert("""
            INSERT OR IGNORE INTO job_event (job_id, seq, type, at, raw)
            VALUES (#{jobId}, #{seq}, #{type}, #{at}, #{raw})
            """)
    int insertEventRow(@Param("jobId") String jobId,
                       @Param("seq") long seq,
                       @Param("type") String type,
                       @Param("at") Instant at,
                       @Param("raw") String raw);

    default void appendEvent(JobEvent event) {
        insertEventRow(event.jobId(), event.seq(), event.type(), event.at(), event.raw());
    }

    /** 回放用：按 seq 升序取这个任务的历史事件原文。 */
    @Select("SELECT raw FROM (SELECT raw, seq FROM job_event WHERE job_id = #{jobId} ORDER BY seq DESC LIMIT #{limit}) ORDER BY seq ASC")
    List<String> findEventRaw(@Param("jobId") String jobId, @Param("limit") int limit);

    /** 删账号时先删事件（子表），否则任务删了事件成孤儿。 */
    @Delete("DELETE FROM job_event WHERE job_id IN (SELECT id FROM job WHERE account_id = #{accountId})")
    int deleteEventsByAccount(@Param("accountId") long accountId);

    @Delete("DELETE FROM job WHERE account_id = #{accountId}")
    int deleteJobsByAccount(@Param("accountId") long accountId);

    /** 级联删除：事件 → 任务。删除顺序不能反。 */
    default void deleteByAccount(long accountId) {
        deleteEventsByAccount(accountId);
        deleteJobsByAccount(accountId);
    }

    /** 超期事件清理，启动时跑一次。 */
    @Delete("DELETE FROM job_event WHERE at < #{threshold}")
    int purgeEventsBefore(@Param("threshold") Instant threshold);

    @Select("SELECT COUNT(*) FROM job WHERE status = #{status}")
    int countByStatus(@Param("status") JobStatus status);

    @Select("SELECT COUNT(*) FROM job WHERE status = #{status} AND finished_at >= #{since}")
    int countFinishedSince(@Param("status") JobStatus status, @Param("since") Instant since);

    /** 任务列表（带账号名），按创建时间倒序。 */
    @Select("""
            <script>
            SELECT j.id, j.account_id, a.name AS account_name, j.status, j.course_list, j.options_json, j.progress,
                   j.current_task, j.error, j.exit_code, j.created_at, j.started_at, j.finished_at
            FROM job j LEFT JOIN account a ON a.id = j.account_id
            <where>
                <if test="status != null">j.status = #{status}</if>
            </where>
            ORDER BY j.created_at DESC LIMIT #{limit}
            </script>
            """)
    List<JobWithAccount> findWithAccount(@Param("status") JobStatus status, @Param("limit") int limit);

    /** 最近结束的（成功/失败/取消），按结束时间倒序。 */
    @Select("""
            SELECT j.id, j.account_id, a.name AS account_name, j.status, j.course_list, j.options_json, j.progress,
                   j.current_task, j.error, j.exit_code, j.created_at, j.started_at, j.finished_at
            FROM job j LEFT JOIN account a ON a.id = j.account_id
            WHERE j.status IN ('SUCCESS', 'FAILED', 'CANCELLED')
            ORDER BY j.finished_at DESC LIMIT #{limit}
            """)
    List<JobWithAccount> findRecentFinished(@Param("limit") int limit);

    /**
     * 联表查询的载体：任务 + 账号名。它是**查询投影**，不是对外形状，所以留在这里而不进 dto。
     * 账号被删掉时 accountName 为 null，前端显示"已删除的账号"。
     */
    public record JobWithAccount(
            // 任务 id。
            String id,
            // 属于哪个账号。
            long accountId,
            // 账号名；null = 账号已被删除。
            String accountName,
            // 创建任务时的参数，用于展示实际并发数。
            String optionsJson,
            // 任务状态。
            JobStatus status,
            // 这次要刷的课程 id。
            List<String> courseList,
            // 当前任务点百分比 0–100。
            int progress,
            // 当前任务点名字；还没出过进度为 null。
            String currentTask,
            // 失败原因；成功为 null。
            String error,
            // 建任务时间。
            String createdAt,
            // 起进程时间；还在排队为 null。
            String startedAt,
            // 结束时间；没结束为 null。
            String finishedAt,
            // 进程退出码。
            Integer exitCode
    ) {
    }
}
