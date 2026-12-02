package com.ingsis.snippet.observability

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Una línea en el log por cada pedido que atiende el servicio: método, ruta, status, cuánto tardó y quién lo hizo.
 * Con el `requestId` en el MDC, es lo que permite seguir un pedido por todos los servicios: buscando su id aparece
 * una línea en nginx, esta, una por cada llamado a otro servicio ([com.ingsis.snippet.clients.OutgoingCallLogging])
 * y la de cada servicio interno por el que pasó, aunque haya salido bien.
 *
 * INFO para todo lo que se respondió, incluidos los 4xx (un snippet inválido o sin permiso es una respuesta
 * esperada), y WARN para los 5xx. Si el pedido termina con una excepción que nadie atrapó, se loguea como 500.
 *
 * Corre justo después de [RequestIdFilter], antes que Spring Security: un pedido rechazado por el token también
 * queda en el log. Por eso el usuario no está en el MDC cuando se escribe la línea (lo pone y lo saca
 * [UserLogContextFilter], más adentro): lo deja en un atributo del pedido. El health check no se loguea: Swarm le
 * pega cada 10 segundos.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class AccessLogFilter : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest) = request.requestURI.startsWith("/actuator")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val started = System.nanoTime()
        var failed = false
        try {
            chain.doFilter(request, response)
        } catch (e: Exception) {
            failed = true
            throw e
        } finally {
            val status = if (failed) HttpServletResponse.SC_INTERNAL_SERVER_ERROR else response.status
            val durationMs = (System.nanoTime() - started) / 1_000_000
            val path = request.requestURI + request.queryString?.let { "?$it" }.orEmpty()
            withLogContext(
                USER to request.getAttribute(USER),
                "method" to request.method,
                "path" to path,
                "status" to status,
                "durationMs" to durationMs,
            ) {
                if (status >= 500) {
                    log.warn("{} {} -> {} ({} ms)", request.method, path, status, durationMs)
                } else {
                    log.info("{} {} -> {} ({} ms)", request.method, path, status, durationMs)
                }
            }
        }
    }

    private companion object {
        val log: Logger = LoggerFactory.getLogger(AccessLogFilter::class.java)
    }
}
