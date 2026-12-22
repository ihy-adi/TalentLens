package com.talentlens.common.error;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({ResponseEntityExceptionHandler.class, AccessDeniedException.class,
        jakarta.validation.ConstraintViolationException.class})
public class ErrorHandlingAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(ResponseEntityExceptionHandler.class)
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    /** Only for services with a database; the gateway and stateless services have no spring-tx. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(DataIntegrityViolationException.class)
    static class PersistenceErrors {

        @Bean
        @ConditionalOnMissingBean
        PersistenceExceptionHandler persistenceExceptionHandler() {
            return new PersistenceExceptionHandler();
        }
    }
}
