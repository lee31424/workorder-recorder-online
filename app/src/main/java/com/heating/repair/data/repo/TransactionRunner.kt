package com.heating.repair.data.repo

/**
 * 事务执行器：生产环境由 Room 的 `withTransaction` 实现；
 * 单元测试可注入直通实现或记录型实现。
 */
interface TransactionRunner {
    suspend fun <T> run(block: suspend () -> T): T
}

object NoOpTransactionRunner : TransactionRunner {
    override suspend fun <T> run(block: suspend () -> T): T = block()
}
