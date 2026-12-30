package com.vid2note.task;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 任务单测用事务管理器：记录是否在事务回调内、提交/回滚次数，不连库。 */
final class TaskTestTx implements PlatformTransactionManager {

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
