package com.landfall.common.persistence;

import java.util.Objects;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 事务模板构造工具：需要快照隔离的读入口统一用 {@link #readOnlyRepeatableRead} 显式开启只读事务。
 *
 * <p>Spring 的事务属性源默认只对 public 方法生效，包级私有或 protected 方法上的 {@code @Transactional}
 * 会被静默忽略，同类内部自调用同样绕过代理；这两种情况下注解都不会开启事务。读路径因此一律走模板，
 * 不依赖注解是否被代理拦截。
 */
public final class TransactionTemplates {

    private TransactionTemplates() {}

    /** 基于给定模板的事务管理器派生一份只读 + {@code REPEATABLE_READ} 模板。 */
    public static TransactionTemplate readOnlyRepeatableRead(TransactionTemplate template) {
        Objects.requireNonNull(template, "template must not be null");
        PlatformTransactionManager manager =
                Objects.requireNonNull(template.getTransactionManager(), "transactionManager must not be null");
        TransactionTemplate readOnly = new TransactionTemplate(manager);
        readOnly.setReadOnly(true);
        readOnly.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return readOnly;
    }
}
