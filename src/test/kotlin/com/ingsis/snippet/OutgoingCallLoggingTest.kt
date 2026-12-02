package com.ingsis.snippet

import com.ingsis.snippet.clients.ClientsConfig
import com.ingsis.snippet.clients.HttpTimeouts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.HttpStatus
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withException
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.ResourceAccessException
import java.io.IOException
import kotlin.test.assertTrue

/** Cada llamado a otro servicio queda en el log: a cuál, qué se pidió, qué respondió y cuánto tardó. */
@ExtendWith(OutputCaptureExtension::class)
class OutgoingCallLoggingTest {
    private val config = ClientsConfig()
    private val builder =
        config.restClientBuilder(
            "http://permission-service:8080",
            "http://language-service:8080",
            config.timeoutsByService(HttpTimeouts(), "http://language-service:8080"),
        )
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = builder.build()

    private fun get(url: String) =
        client
            .get()
            .uri(url)
            .retrieve()
            .toBodilessEntity()

    private fun CapturedOutput.line(text: String) = out.lines().single { text in it }

    @Test
    fun `un llamado deja a quien se le pidio que y despues lo que respondio`(output: CapturedOutput) {
        server.expect(requestTo("http://asset-service:8080/v1/asset/snippets/abc")).andRespond(withSuccess())

        get("http://asset-service:8080/v1/asset/snippets/abc")

        val asked = output.out.indexOf("→ Le pide a asset-service: leer el código")
        val answered = output.out.indexOf("← asset-service respondió 200 (")
        assertTrue(asked in 0 until answered, output.out)
    }

    @Test
    fun `la query no se loguea`(output: CapturedOutput) {
        server.expect(requestTo("https://tenant.auth0.com/api/v2/users?q=ana")).andRespond(withSuccess())

        get("https://tenant.auth0.com/api/v2/users?q=ana")

        assertTrue("q=ana" !in output.line("→ Le pide a Auth0: buscar usuarios"))
        output.line("← Auth0 respondió 200 (")
    }

    @Test
    fun `un 5xx queda en WARN`(output: CapturedOutput) {
        server.expect(requestTo("http://language-service:8080/lint")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE))

        runCatching { get("http://language-service:8080/lint") }

        val line = output.line("← language-service respondió 503 (")
        assertTrue("WARN" in line, line)
    }

    @Test
    fun `un servicio que no responde queda en WARN y la excepcion sigue subiendo`(output: CapturedOutput) {
        server.expect(requestTo("http://permission-service:8080/permissions")).andRespond(withException(IOException("Connection refused")))

        assertThrows<ResourceAccessException> { get("http://permission-service:8080/permissions") }

        val line = output.line("← permission-service no respondió (")
        assertTrue("WARN" in line && "Connection refused" in line, line)
    }
}
