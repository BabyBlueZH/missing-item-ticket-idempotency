# 少件售后工单并发实验

同一笔申请使用同一个 `applicationId`。首次提交写入一行，原样重试返回原工单编号。同一个标识关联了不同内容时，接口返回冲突。

| 请求 | HTTP | 响应与数据库 |
| --- | --- | --- |
| 首次提交 | 201 | 返回新工单编号，`created=true` |
| 同一申请、相同订单行和数量 | 200 | 返回原工单编号，`created=false` |
| 同一申请、不同订单行或数量 | 409 | 保留已写入的工单 |

`POST /api/missing-item-tickets` 请求体示例。

```json
{
  "applicationId": "981717b8-a831-4e88-ac75-db798ac8f08f",
  "orderLineId": 1001,
  "missingQuantity": 2
}
```

## 在 Windows 上重跑

使用 JDK 21、Maven 和独立的 MySQL 8 测试库。首次准备时，在该实例的 MySQL 管理会话中创建数据库。将示例口令替换成实验库自己的口令。

```sql
CREATE DATABASE loopforge_ticket_lab CHARACTER SET utf8mb4;
CREATE USER 'ticket_lab'@'127.0.0.1' IDENTIFIED BY '<实验口令>';
GRANT SELECT, INSERT ON loopforge_ticket_lab.* TO 'ticket_lab'@'127.0.0.1';
USE loopforge_ticket_lab;
source src/main/resources/schema.sql
```

在实验目录打开 PowerShell。把端口改成独立 MySQL 实例的端口。

```powershell
$env:TICKET_JDBC_URL = 'jdbc:mysql://127.0.0.1:3306/loopforge_ticket_lab?sslMode=REQUIRED'
$env:TICKET_DB_USER = 'ticket_lab'
$env:TICKET_DB_PASSWORD = Read-Host '实验库口令' -MaskInput

mvn.cmd -B '-Dtest=TicketMySqlTest' test
mvn.cmd -B '-Dtest=TicketMySqlTest#concurrentRequestsReturnTheSameTicket' test
```

第一条命令运行首次、连续和并发三项测试，其中连续用例还检查 `409`。第二条命令单独重跑并发用例。测试使用随机 UUID。两个 MockMvc 请求在 MyBatis 执行各自的 `INSERT` 前会合，断言一个返回 `201`，一个返回 `200`，并通过 SQL 核对两次响应的编号都等于该申请在真实 MySQL 中唯一一行的编号。

要手动调用接口，可在有以上三个环境变量的窗口运行 `mvn.cmd spring-boot:run`，随后向 `http://127.0.0.1:8080/api/missing-item-tickets` 发送 POST 请求。

## 亲手复现先查后写的竞态

先在独立实验库建一张演示表。这张表故意允许重复的申请标识。

```sql
USE loopforge_ticket_lab;
CREATE TABLE IF NOT EXISTS race_demo (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    application_id VARCHAR(40) NOT NULL
) ENGINE=InnoDB;
```

打开两个 MySQL 窗口，分别执行下面三句。重跑时，两边换成同一个未使用过的值。

```sql
USE loopforge_ticket_lab;
SET autocommit = 1;
SELECT COUNT(*) FROM race_demo WHERE application_id = 'manual-race-01';
```

等两个窗口都查到 `0`，再在两边各执行一次这条写入。

```sql
INSERT INTO race_demo (application_id) VALUES ('manual-race-01');
```

再查一次得到 `2`。两个窗口各自的查询都发生在对方写入之前，因此都判断可以写。实际接口直接执行 `INSERT`，由 InnoDB 的 `UNIQUE (application_id)` 决定哪个写入成功。收到重复键错误的请求以新的自动提交读取拿到原记录，并核对申请内容。

实际验收命令和运行状态见 [LOOPFORGE_RUN.md](LOOPFORGE_RUN.md)。
