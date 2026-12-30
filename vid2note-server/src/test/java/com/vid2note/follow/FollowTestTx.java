package com.vid2note.follow;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 订阅单测用的事务管理器：记录当前是否处于事务回调内，不连库。
 * 现有用例只要求 txTemplate 能正常执行回调；事务边界用例通过 active 断言
 * 外部客户端调用发生在事务之外、数据库写入发生在事务回调内。
 */
final class FollowTestTx implements PlatformTransactionManager {

    boolean active;
    int begun;
    int committed;
    int rolledBack;

    @Override
    public TransactionStatus getTransaction(TransactionDefinition definition) {
        active = true;
        begun++;
        return new SimpleTransactionStatus();
    }

    @Override
    public void commit(TransactionStatus status) {
        active = false;
        committed++;
    }

    @Override
    public void rollback(TransactionStatus status) {
        active = false;
        rolledBack++;
    }
}
