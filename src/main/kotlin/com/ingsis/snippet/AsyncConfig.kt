package com.ingsis.snippet

import org.slf4j.MDC
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskDecorator
import org.springframework.scheduling.annotation.EnableAsync

/**
 * Prende `@Async`. Lo que se anota así corre en el executor que arma Spring Boot
 * (`spring.task.execution.*`): hoy, solo los tests que se corren al actualizar un snippet (US16).
 */
@Configuration
@EnableAsync
class AsyncConfig {
    /**
     * Lo que corre con `@Async` lleva el MDC de quien lo lanzó: los tests que se corren al actualizar un snippet
     * loguean (y le pasan a language-service) el `requestId` del update. Spring Boot le aplica al executor el único
     * [TaskDecorator] que haya.
     */
    @Bean
    fun logContextPropagation() =
        TaskDecorator { task ->
            val context = MDC.getCopyOfContextMap()
            Runnable {
                val previous = MDC.getCopyOfContextMap()
                if (context == null) MDC.clear() else MDC.setContextMap(context)
                try {
                    task.run()
                } finally {
                    if (previous == null) MDC.clear() else MDC.setContextMap(previous)
                }
            }
        }
}
