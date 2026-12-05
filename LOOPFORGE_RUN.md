# LoopForge Local 运行记录

## 2026 年 11 月 19 日验收

Java 实验通过。LoopForge Local 官方 Codex 入口仍待实际跑通。

本机版本为 Node.js 24.12.0、Python 3.14.0、JDK 21.0.4、Maven 3.9.11 和 MySQL 8.0.43。项目使用 Spring Boot 4.1.2、MyBatis-Plus 3.5.18.1 和 MySQL Connector/J 9.7.0。

| 测试 | 响应 | 实际工单号 | 同一申请的 MySQL 行数 |
| --- | --- | --- | --- |
| 首次提交 | 201 | 6 | 1 |
| 连续提交 | 201、200 | 1、1 | 1 |
| 并发提交 | 200、201 | 4、4 | 1 |
| 单独重跑并发 | 201、200 | 7、7 | 1 |

全量执行显示 `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`。单独重跑显示 `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`。两次 Maven 都显示 `BUILD SUCCESS` 并退出 0。连续用例还断言修改申请内容返回 `409`，原有工单及其数据保留。

- [三项测试日志](work/maven-integration-completed.log)
- [并发单跑日志](work/maven-concurrent-completed.log)
- [MySQL 版本、库名与索引查询](work/mysql-verification.log)

## Java 验收实际走法

1. 上一次 Maven 运行中执行连接断开，返回 `exec-server transport disconnected`，没有编译和测试结果。
2. 恢复命令执行后，在原实验目录运行 `mvn.cmd -B -o -s work/maven-offline.xml test`，Maven 在创建原目录的 `target/classes` 时失败。[原目录日志](work/maven-original-directory.log)
3. 将实验源码、测试、POM 和离线 Maven 配置复制到 `D:\GitHub_Program\loopforge-missing-item-ticket`。逐文件核对了它们与原目录的 SHA-256，项目源码和配置一致。使用同一份 Maven 配置完成编译及测试。
4. 独立的 MySQL TCP 连接报 Winsock `10013`，MySQL 命名管道连接报 Windows 错误 `5`。最终用 Windows 共享内存连接真实 MySQL，关闭其 TCP 监听。验证专用的 SocketFactory 只改变 Connector/J 与本机 MySQL 的连接方式。Mockito 改为 JVM 启动时加载代理，解决在当前环境动态附加时挂起的问题。两项 Maven 命令结束后，测试实例已关闭。

## 实际运行命令

在工程根目录运行下面的命令，可用本机已缓存的依赖重跑同一次验收路径。README 给出了通过常规 MySQL TCP 连接复跑的方式。

```powershell
$repo = 'D:\MavenRepository\repository'
$driver = "$repo\com\mysql\mysql-connector-j\9.7.0\mysql-connector-j-9.7.0.jar"
$jna = "$repo\net\java\dev\jna\jna\5.17.0\jna-5.17.0.jar"
$jnaPlatform = "$repo\net\java\dev\jna\jna-platform\5.17.0\jna-platform-5.17.0.jar"
New-Item -ItemType Directory -Path work/validation-classes -Force | Out-Null
javac.exe --release 21 -cp "$driver;$jna;$jnaPlatform" -d work/validation-classes work/SharedMemorySocketFactory.java
pwsh -NoProfile -File work/replay-shared-memory.ps1
```

[重跑脚本](work/replay-shared-memory.ps1)在临时 MySQL 中建库、建表，设置 JDBC 环境变量，随后执行下列实际 Maven 命令。脚本里的 `@testOptions` 展开为校验辅助类路径、Mockito JVM 代理和 Surefire 超时。

```powershell
mvn.cmd -B -o -s work/maven-offline.xml @testOptions '-Dtest=TicketMySqlTest' test
mvn.cmd -B -o -s work/maven-offline.xml @testOptions '-Dtest=TicketMySqlTest#concurrentRequestsReturnTheSameTicket' test
```

## LoopForge Local

- 核对了 Tencent/LoopForge 的官方 Local 使用文档和 Codex 入口 `$devflow-codex start <需求>`。[官方文档](https://github.com/Tencent/LoopForge/blob/01ef8dd9a578c042df9c4a9c2ece019239f7ec4d/docs/local/usage.zh-CN.md)
- 实际执行了 npm CLI 的 `plan codex` 和 `install codex`。两个命令在访问 `registry.npmjs.org` 时均报 `getaddrinfo ENOTFOUND`。Java 验收后的 npm 包查询仍报相同错误。[计划日志](work/loopforge-plan.log) · [安装日志](work/loopforge-install.log) · [复查日志](work/loopforge-registry-recheck.log)
- 按腾讯仓库对应提交的官方源码资产依次读取 Phase 0、small / SOLO 相关文件，建立任务状态和报告，并在这一流程下开始实现。后续 Java 验收使用独立 Maven 流程。保留了 LoopForge `SOLO: in_progress` 的记录。[阶段状态](artifacts/missing-item-ticket/workflow-state.json)
- Java 验收已完成。LoopForge 仍需具备 npm registry 访问条件的执行会话，才能重跑安装和官方 Codex 入口。当前没有等待用户审批的 SOLO 步骤。
