---
task_id: missing-item-ticket
stage: SOLO
author: solo-developer
date: 2026-11-19
run_mode: auto
---

# 单角色运行记录

## 需求理解与简化设计

数据库唯一键约束申请 UUID。直接 INSERT，只有触发重复键时才按 UUID 读取原工单并比较申请内容。Hikari 使用自动提交，读取在独立语句中进行。集成测试从 MVC 入口发送独立请求，用 MyBatis 拦截器在测试中让两个 INSERT 同时到达执行点，直接查询真实 MySQL 验证行数和编号。

### files_whitelist（5 文件）

- pom.xml
- src/main/resources/application.properties
- src/main/resources/schema.sql
- src/main/java/lab/ticket/TicketApplication.java
- src/test/java/lab/ticket/TicketMySqlTest.java

范围是一个接口与一张表。主要风险是重复键后的 JDBC 连接可见性，以及本地 TCP 和依赖下载受限。
