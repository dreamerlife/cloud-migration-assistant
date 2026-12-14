package com.cma.dbsync;

/**
 * 数据库增量同步（PRD DB-03）。由迁移执行节点以子进程启动：
 *   db-sync --spec /path/task.json --status-port 18080
 * 读取 Debezium 变更事件，按主键幂等写入目标库，按事务顺序应用；
 * 通过 status-port 暴露增量延迟（秒）供节点上报。
 */
public final class Main {

    public static void main(String[] args) {
        // TODO(DB-03): 解析任务规格，构建 DebeziumEngine，写入目标库并上报延迟
        System.out.println("db-sync skeleton");
    }
}
