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
 * Dos líneas en el log por cada pedido que atiende el servicio: una cuando llega (`→ Llega POST /snippets: crear
 * un snippet`) y otra cuando responde (`← Responde 201 (230 ms)`, con el método, la ruta y el usuario en el MDC).
 * Todo lo que pasa mientras se atiende queda entre las dos, incluidos los llamados a otros servicios
 * ([com.ingsis.snippet.clients.OutgoingCallLogging]) y las líneas que esos servicios escriben con el mismo
 * `requestId`: buscando el id de un pedido se lee de arriba a abajo cómo pasó por todos los servicios.
 *
 * La de la respuesta va en INFO, incluidos los 4xx (un snippet inválido o sin permiso es una respuesta esperada),
 * y en WARN si es un 5xx. Si el pedido termina con una excepción que nadie atrapó, se loguea como 500.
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
        val method = request.method
        val path = request.requestURI + request.queryString?.let { "?$it" }.orEmpty()
        val description = ROUTES.describe(method, request.requestURI)?.let { ": $it" }.orEmpty()
        withLogContext("method" to method, "path" to path) { log.info("→ Llega {} {}{}", method, path, description) }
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
            withLogContext(
                USER to request.getAttribute(USER),
                "method" to method,
                "path" to path,
                "status" to status,
                "durationMs" to durationMs,
            ) {
                if (status >= 500) {
                    log.warn("← Responde {} ({} ms)", status, durationMs)
                } else {
                    log.info("← Responde {} ({} ms)", status, durationMs)
                }
            }
        }
    }

    private companion object {
        val log: Logger = LoggerFactory.getLogger(AccessLogFilter::class.java)
    }
}
