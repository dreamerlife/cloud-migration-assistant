package com.cma.platform.persistence;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

/**
 * 把容器中的数据源包装为 {@link TenantAwareDataSource}，使每次取连接都设置 app.tenant_id。
 * 用 BeanPostProcessor 而非再声明一个数据源 Bean，避免与自动配置的数据源循环依赖。
 */
@Component
public class TenantDataSourceBeanPostProcessor implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof DataSource dataSource && !(bean instanceof TenantAwareDataSource)) {
            return new TenantAwareDataSource(dataSource);
        }
        return bean;
    }
}
