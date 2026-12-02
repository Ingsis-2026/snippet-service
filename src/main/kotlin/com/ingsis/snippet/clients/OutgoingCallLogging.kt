package com.ingsis.snippet.clients

import com.ingsis.snippet.observability.withLogContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import java.io.IOException

/**
 * Una línea en el log por cada llamado HTTP que hace el servicio: a qué servicio, método, ruta, status y cuánto
 * tardó. Con el `requestId` del pedido (o del mensaje del stream) en el MDC, se ve por dónde pasó: permission-service
 * y language-service tienen además su propia línea con el mismo id, y asset-service, que es de la cátedra y no lo
 * recibe, aparece solo acá.
 *
 * Sin la query: la de Auth0 (buscar usuarios para compartir) lleva lo que escribió el usuario. Las de
 * permission-service sí quedan en su propio log.
 *
 * INFO si respondió, aunque sea con un 4xx (un permiso que no existe es un 404 esperado); WARN si respondió con
 * un 5xx o no respondió (timeout, conexión rechazada), y la excepción sigue subiendo.
 */
class OutgoingCallLogging : ClientHttpRequestInterceptor {
    override fun intercept(
        request: HttpRequest,
        body: ByteArray,
        execution: ClientHttpRequestExecution,
    ): ClientHttpResponse {
        val target = request.uri.host + if (request.uri.port == -1) "" else ":${request.uri.port}"
        val method = request.method.name()
        val path = request.uri.rawPath
        val started = System.nanoTime()
        try {
            val response = execution.execute(request, body)
            val status = response.statusCode.value()
            val ms = (System.nanoTime() - started) / 1_000_000
            withLogContext("target" to target, "method" to method, "path" to path, "status" to status, "durationMs" to ms) {
                if (status >= 500) {
                    log.warn("Llamado a {}: {} {} -> {} ({} ms)", target, method, path, status, ms)
                } else {
                    log.info("Llamado a {}: {} {} -> {} ({} ms)", target, method, path, status, ms)
                }
            }
            return response
        } catch (e: IOException) {
            val ms = (System.nanoTime() - started) / 1_000_000
            withLogContext("target" to target, "method" to method, "path" to path, "durationMs" to ms) {
                log.warn("Llamado a {}: {} {} -> sin respuesta ({} ms): {}", target, method, path, ms, e.toString())
            }
            throw e
        }
    }

    private companion object {
        val log: Logger = LoggerFactory.getLogger(OutgoingCallLogging::class.java)
    }
}
