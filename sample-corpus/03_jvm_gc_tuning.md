# JVM 内存模型、垃圾收集器与线上 OOM 排查实战

## JVM 运行时内存区域与逃逸分析

JVM 内存可划分为线程私有的**虚拟机栈、本地方法栈、程序计数器**，以及线程共享的**堆（Heap）**和**元空间（Metaspace）**。绝大多数业务对象实例分配在堆中，也是 GC（垃圾回收）的主要战场。

### 栈上分配与标量替换
- HotSpot 虚拟机通过 JIT 逃逸分析判断对象是否不会逃逸出当前方法作用域。
- 若对象未逃逸，JVM 可执行**标量替换**（将对象拆解为基本类型局部变量直接放在栈帧或寄存器中）与**锁消除**，大幅降低堆内存分配压力和 GC 回收频率。

## G1 垃圾收集器原理与调优

G1（Garbage-First）是 JDK 9~JDK 21 默认的服务端垃圾收集器，面向大堆内存和**可预测的停顿时间目标（STW）**设计。

### Region 与 Remembered Set（RSet）
- G1 放弃了传统物理连续的分代布局，将整个堆划分为 2048 个左右大小相等的独立 **Region**（每个 1MB~32MB），动态扮演 Eden、Survivor、Old 和 Humongous（大对象，超过单个 Region 50%）角色。
- 为了避免 Young GC 时扫描整个老年代寻找跨代引用，每个 Region 维护一个 **Remembered Set（RSet）**，借助写屏障与 Card Table 记录“其他 Region 指向本 Region 的引用”，大幅缩短根扫描耗时。

### Mixed GC 与关键参数
- G1 维护每块 Region 的回收价值（可释放空间 / 预估停顿耗时），在 **Mixed GC** 阶段优先回收垃圾占比最高的 Region。
- 常用线上参数：`-Xms4g -Xmx4g`（固定堆大小防止动态扩容抖动）、`-XX:+UseG1GC`、`-XX:MaxGCPauseMillis=200`（软目标停顿上限，不宜设得过小如 10ms 以免频繁触发 GC）、`-XX:InitiatingHeapOccupancyPercent=45`（触发并发标记的堆占用阈值）。

## ZGC 低延迟设计：染色指针与读屏障

当业务对 P99 延迟极其敏感（如交易网关、实时风控要求 STW < 1ms~10ms）时，推荐切换至 **ZGC**（JDK 17+ 生产可用，JDK 21+ 支持分代 ZGC）。

### 两大核心黑科技
- **染色指针（Colored Pointers）**：ZGC 将 GC 元数据标志位（`Marked0`、`Marked1`、`Remapped`）直接存放在 64 位对象指针的高位中，而不是对象头里，使得标记和并发重定位阶段无需反复访问对象本体。
- **读屏障（Load Barrier）**：在并发转移对象期间，应用线程读取对象引用时会触发极轻量的读屏障，检查指针颜色；如果发现对象已被移动到新地址，读屏障会自动修正引用（自愈能力），从而实现**几乎全程与业务线程并发执行**，停顿时间不再随堆内存增大而线性增长。

## 常见 OOM 场景与排查流程

线上常见的 **OOM（OutOfMemoryError，内存溢出）** 主要有三类：
1. **`java.lang.OutOfMemoryError: Java heap space`**：堆内存不足，常见原因包括大结果集一次性查库（未分页）、静态集合持续 `put` 未清理、或存在内存泄漏导致老年代无法释放。
2. **`java.lang.OutOfMemoryError: Metaspace`**：动态代理或类加载器泄漏（如频繁动态生成 CGLib / Groovy 类）撑爆元空间。
3. **`java.lang.OutOfMemoryError: unable to create native thread`**：创建线程数超出操作系统 `ulimit -u` 或剩余虚拟内存限制，常由无界线程池或异步任务失控引发。

### 标准线上排查步骤
1. 启动参数务必提前配置 **`-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/data/dumps/`**，确保崩溃瞬间自动保留内存快照（`.hprof`）。
2. 使用 **`jstat -gcutil <pid> 1000`** 观察老年代（O）占比与 FGC 频率；若发现 CPU 飙高同时线程阻塞，执行 **`jstack <pid>`** 抓取线程栈，配合 `top -Hp <pid>` 将高负载线程 ID 转为十六进制定位死循环或锁争用点。
3. 将导出的 `.hprof` 堆转储文件导入 **Eclipse MAT（Memory Analyzer Tool）**，查看 **Leak Suspects** 报告和 **Dominator Tree（支配树）**，顺着 GC Roots 引用链定位持有大量无用对象的业务类与集合。
