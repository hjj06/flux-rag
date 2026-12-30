# Spring 声明式事务原理、失效场景与传播机制

## Spring 声明式事务代理原理

Spring 的 `@Transactional` 基于 **AOP 动态代理**（JDK 动态代理或 CGLib 字节码增强）实现。当外部对象调用带有 `@Transactional` 注解的 Bean 方法时，实际命中的是代理对象：代理先从 `DataSourceTransactionManager` 获取连接并关闭自动提交（`autoCommit = false`），执行目标方法，正常结束则提交（`commit`），捕获到匹配回滚规则的异常则执行回滚（`rollback`）。

### 为什么必须理解代理边界
- 只要调用**没有经过代理对象**，或者事务管理器无法感知异常与连接，声明式事务就会静默失效，且编译期不会报任何错误，极易酿成生产环境脏数据事故。

## 七大经典事务失效场景

1. **同类内部自调用（最常见）**：在 `ServiceA.methodA()` 中直接调用 `this.methodB()`（其中 `methodB` 标注了 `@Transactional`），由于 `this` 指向原始目标对象而非代理对象，事务切面不会生效。解决方式：将方法拆分到独立 Bean、注入自身代理，或改用 `TransactionTemplate` 编程式事务。
2. **方法访问权限非 `public`**：Spring AOP 默认只代理 `public` 方法，在 `private`、`protected` 或包私有方法上加 `@Transactional` 通常不会生效。
3. **异常被 `try-catch` 吞掉未重新抛出**：业务代码捕获异常后仅打日志未向外抛，代理层认为方法执行成功，会直接提交事务。若确需局部捕获，应手动调用 `TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()`。
4. **抛出了非 `RuntimeException` 的受检异常**：`@Transactional` 默认仅对 `RuntimeException` 和 `Error` 回滚，遇到 `IOException`、`SQLException` 等受检异常不会自动回滚；务必显式配置 **`@Transactional(rollbackFor = Exception.class)`**。
5. **底层数据库引擎不支持事务**：例如 MySQL 旧版表误用 `MyISAM` 引擎而非 `InnoDB`，即使 Spring 发出 rollback 指令数据也无法撤销。
6. **类未被 Spring 容器管理**：忘记标注 `@Service` / `@Component`，或通过 `new MyService()` 手动实例化。
7. **多线程异步调用跨线程失效**：Spring 使用 `ThreadLocal` 绑定当前数据库连接与事务上下文，在 `@Async` 或新建子线程中执行的 DB 操作拥有独立连接，不会加入主线程事务。

## 核心事务传播机制（Propagation）

当事务方法 A 调用事务方法 B 时，传播行为决定 B 如何在事务边界中运行：

- **`REQUIRED`（默认）**：如果当前已有事务则加入该事务；没有则新建。适合绝大多数核心写操作，任意一方抛异常通常会导致整个事务回滚。
- **`REQUIRES_NEW`**：无论当前是否存在事务，都**挂起当前事务并开启一个全新独立事务**。典型场景：记录**审计日志、操作流水或死信告警记录**，即使主业务事务回滚，日志也必须可靠落库。但需警惕连接池死锁风险（同一请求同时占用两个数据库连接）。
- **`NESTED`（嵌套事务）**：基于数据库 **Savepoint（保存点）** 实现。子事务失败可仅回滚到保存点，由父事务决定是否继续；但父事务一旦回滚，所有子嵌套事务也随之回滚。

## 长事务拆分与避坑实践

- **禁止在事务内执行远程 RPC / HTTP / MQ 发送 / 文件 IO**：例如调用大模型 API 或 Python 解析引擎通常耗时数秒，包裹在 `@Transactional` 中会长时间霸占数据库连接池，瞬间拖垮全站吞吐。
- **最佳实践：编程式细粒度事务 + 事务提交后触发异步事件**：先落库创建 `PENDING` 记录并迅速提交短事务，再通过 `TransactionSynchronizationManager.registerSynchronization` 的 **`afterCommit()`** 回调投递消息队列或触发后台异步 Worker，彻底杜绝“消息已发出但主事务未提交导致消费者查不到记录”的经典竞态 Bug。
