package com.netguardian.common.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.netguardian.common.audit.AuditService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;

/** Registers the shared error handler, request-id filter and (when a datasource exists) the audit service. */
@AutoConfiguration(after = JdbcTemplateAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class NetGuardianWebAutoConfiguration {

    @Bean
    GlobalExceptionHandler netGuardianExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    @Bean
    FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
        FilterRegistrationBean<RequestIdFilter> reg = new FilterRegistrationBean<>(new RequestIdFilter());
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return reg;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(JdbcTemplate.class)
    static class AuditConfiguration {
        @Bean
        @ConditionalOnBean(JdbcTemplate.class)
        AuditService auditService(JdbcTemplate jdbc, ObjectMapper mapper) {
            return new AuditService(jdbc, mapper);
        }

        @Bean
        @ConditionalOnBean(JdbcTemplate.class)
        com.netguardian.common.audit.InternalAuditController internalAuditController(AuditService audit) {
            return new com.netguardian.common.audit.InternalAuditController(audit);
        }
    }
}
