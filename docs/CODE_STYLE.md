# 代码风格约定：Rust 味儿的 Java

> 你不必学 Rust 语法。Rust 值得抄的是三条纪律——**默认不可变、错误显式、所有权清晰**。下面的规则在 Java 21 里都能原样落地。
> 适用于 `backend/`。前端 `frontend/` 沿用同样的命名与注释思路。

## 一、默认不可变

- 所有字段加 `private final`。写不出 `final` 的字段，先问它是不是该是参数。
- 依赖走构造器注入，**不写 setter**。Spring 的构造器注入天然贴合这一点。
- 集合用 `List.of(...)`、`Map.of(...)` 造；**返回空集合，绝不返回 null**。
- 要"修改"一个对象时，新建一个 record（copy-with），不原地改。

```java
// 好的写法：构造完就不可动
public record HealthStatus(String status, Instant checkedAt) {
    public static HealthStatus ok() {
        return new HealthStatus("ok", Instant.now());
    }
}
```

## 二、错误显式，不要拿异常当流程

- **业务上的"失败"是返回值，不是 exception。** 异常只留给真正的意外（磁盘掉了、程序 bug）。
- 用 `sealed interface` 表达"要么成功要么失败"，等价于 Rust 的 `Result<T, E>`：

```java
public sealed interface Result<T> permits Result.Ok, Result.Failed {
    record Ok<T>(T value) implements Result<T> {}
    record Failed<T>(String reason) implements Result<T> {}
}
```

- 用 Java 21 的 `switch` 模式匹配去处理它。**编译器会逼你把所有分支写全**——这正是 Rust `match` 最有价值的性质：

```java
String text = switch (result) {
    case Result.Ok<T> ok -> "成功：" + ok.value();
    case Result.Failed<T> bad -> "失败：" + bad.reason();
};
```

- 可能为空的东西用 `Optional`，**方法签名里绝不返回 null**。

## 三、构造即合法

- 数据载体一律用 `record`，不要写一堆 getter/setter 的 class。
- 校验写在构造器里（compact constructor），别让一个非法对象被造出来：

```java
public record Account(String username, String password) {
    public Account {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("账号不能为空");
        }
    }
}
```

- **不用 Lombok。** `@Data` 会自动生成 setter，对象就随时能变形，和"默认不可变"冲突。省下的样板代码不值得换掉这条纪律。

## 四、小函数，副作用留在边界

- 纯计算（解析、拼装、校验、格式转换）和副作用（网络、磁盘、打印、起进程）**分开写**，不要把两者混在一个方法里。
- 一个方法超过 30 行就该拆。拆的时候按"这件事做完了没有"切，不按行数硬切。
- 方法名用动词短语，布尔返回用 `is` / `has` / `can` 开头。

## 五、所有权清晰：谁开的谁关

- 文件、流、线程池、子进程，一律有明确的关闭路径；能用 `try-with-resources` 就别手写 `finally`。
- 起了子进程的地方，必须能在失败路径上把它杀掉，否则容器里会攒僵尸进程。

## 六、注释：说"为什么"，用大白话

这是本项目最特别的一条，**要求比一般项目高**：

1. **类顶部一段话**：这个类在系统里负责什么、谁来调它、它不管什么。
2. **每个公开方法一行**：说清"输入什么、吐出什么、什么情况下会失败"。不要写 `@param` / `@return` 那种只复述类型的模板。
3. **反直觉的地方写一句为什么**：比如"这里故意不用缓存，因为上游缓存文件是按目录写的"。
4. **禁止复述代码**。`// 把 status 设为 ok` 这种注释一律删掉。
5. **术语第一次出现时用括号解释**。比如"幂等（同一个请求重复发，结果不变）"。
6. **用日常说法，不用行话**。写"先看看账号能不能登录"，不要写"执行凭证有效性前置校验"。

7. **数据载体的每个字段都要写"用途"，不是复述类型。**
   `record`（以及前端的 `interface`）的每个字段上方一行注释，回答三件事：**谁填的、干什么用、什么时候为空/默认值是什么**。
   例：`// 账号名，联表带出来便于显示。可能为 null（账号被删过）→ 前端显示"已删除的账号"。`
   反面：`// 账号名` —— 等于没写。

8. **每个注入的依赖要写"它是谁 + 这里为什么需要它"。**
   构造器注入的 `private final` 字段上方一行，说清它在这个类里承担什么，以及**不用它会怎样**。
   例：`// 任务表。这里只用它两件事：删账号前查有没有活着的任务、删账号时连带清任务。`
   非注入的字段（线程池、缓存、计数器）同样要写一句，但要说清它是不是本类自己的状态。
   理由：读者往往是刚接手这个项目的人（也包括三天后的你自己），
   `JobRepository jobs` 这种名字只能告诉他"是个任务仓储"，说不出"为什么这个类需要它"。

反面例子：

```java
// 不好：复述代码，等于没写
/** 获取状态 */
public String getStatus() { return status; }
```

正面例子：

```java
/**
 * 查一下服务是不是活着。
 * 只读内存里的状态，不碰数据库也不碰网络，所以可以放心被探活脚本每秒调一次。
 */
public HealthStatus health() {
    return HealthStatus.ok();
}
```

## 七、命名

- 类名是名词（Service / Repository / Controller / Command），方法名是动词。
- 缩写不猜：写 `question` 不写 `q`，写 `configuration` 不写 `cfg`（除非是业界通用缩写如 id、url、http）。
- 布尔字段用 `enabled` / `running`，不要 `flag`、`status2`。
