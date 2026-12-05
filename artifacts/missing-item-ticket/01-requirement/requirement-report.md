---
task_id: missing-item-ticket
stage: PHASE-0
author: 主线程
date: 2026-11-19
run_mode: auto
---

# 需求与影响

在当前实验目录新增一个少件工单提交接口。使用 JDK 21、Spring Boot、MyBatis-Plus 和独立 MySQL 实例，全部数据为模拟数据。

首次返回 201 和工单编号。对同一申请标识和相同内容的重试返回 200 和原编号。申请标识复用但内容不一致时返回 409，保持原记录。用真实 MySQL 检查首提、连续请求、独立并发请求的数据库行数和返回编号。

目录原无业务代码。影响限于一个构建文件、一份配置、一张表、一个 Java 源文件和一个集成测试文件，因此采用 small / SOLO。源码、README、命令及结果和工作流记录为交付件。
