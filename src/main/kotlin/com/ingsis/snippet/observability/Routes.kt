package com.ingsis.snippet.observability

/**
 * Para qué sirve un endpoint, en palabras: lo que dicen los logs al lado del método y la ruta, para que se lean
 * sin conocer la API. [path] es la ruta con sus variables entre llaves, como en los controllers.
 */
class Route(
    private val method: String,
    path: String,
    val description: String,
) {
    private val pattern = Regex(path.replace(Regex("\\{[^}]+}"), "[^/]+"))

    fun matches(
        method: String,
        path: String,
    ) = method == this.method && pattern.matches(path)
}

/** La descripción de la primera ruta que coincide, o null si ninguna. */
fun List<Route>.describe(
    method: String,
    path: String,
): String? = firstOrNull { it.matches(method, path) }?.description

/** Los endpoints de este servicio: lo que pide quien llega por nginx. */
val ROUTES =
    listOf(
        Route("POST", "/snippets", "crear un snippet"),
        Route("GET", "/snippets", "listar los snippets que puede ver el usuario"),
        Route("GET", "/snippets/{id}", "ver un snippet"),
        Route("PUT", "/snippets/{id}", "actualizar un snippet"),
        Route("DELETE", "/snippets/{id}", "borrar un snippet"),
        Route("GET", "/snippets/{id}/lint", "ver qué reglas de lint no cumple un snippet"),
        Route("POST", "/snippets/{id}/format", "formatear el código del editor"),
        Route("GET", "/snippets/{id}/download", "descargar un snippet"),
        Route("POST", "/snippets/{id}/share", "compartir un snippet"),
        Route("GET", "/snippets/{id}/tests", "ver los tests de un snippet"),
        Route("POST", "/snippets/{id}/tests", "crear un test"),
        Route("PUT", "/snippets/{id}/tests/{testId}", "actualizar un test"),
        Route("DELETE", "/snippets/{id}/tests/{testId}", "borrar un test"),
        Route("POST", "/snippets/{id}/tests/{testId}/run", "correr un test"),
        Route("GET", "/rules/formatting", "ver las reglas de formato"),
        Route("PUT", "/rules/formatting", "cambiar las reglas de formato"),
        Route("GET", "/rules/linting", "ver las reglas de lint"),
        Route("PUT", "/rules/linting", "cambiar las reglas de lint"),
        Route("GET", "/users", "buscar usuarios para compartir"),
        Route("GET", "/execution", "abrir una ejecución (WebSocket)"),
    )

/**
 * Lo que este servicio les pide a los demás (language-service, permission-service, asset-service y Auth0). El
 * original va antes que el código actual: `/v1/asset/snippets/{id}-original` también coincide con `{key}`.
 */
val OUTGOING_ROUTES =
    listOf(
        Route("POST", "/validate", "validar el código"),
        Route("POST", "/lint", "lintear el código"),
        Route("POST", "/format", "formatear el código"),
        Route("POST", "/run", "correr el código"),
        Route("GET", "/version", "consultar la versión del parser"),
        Route("POST", "/permissions", "otorgar un permiso"),
        Route("GET", "/permissions", "consultar el permiso del usuario sobre el snippet"),
        Route("GET", "/permissions/snippets", "pedir los snippets que puede ver el usuario"),
        Route("DELETE", "/permissions", "revocar los permisos del snippet"),
        Route("PUT", "/v1/asset/{container}/{key}-original", "guardar el código original"),
        Route("GET", "/v1/asset/{container}/{key}-original", "leer el código original"),
        Route("DELETE", "/v1/asset/{container}/{key}-original", "borrar el código original"),
        Route("PUT", "/v1/asset/{container}/{key}", "guardar el código"),
        Route("GET", "/v1/asset/{container}/{key}", "leer el código"),
        Route("DELETE", "/v1/asset/{container}/{key}", "borrar el código"),
        Route("POST", "/oauth/token", "pedir un access token"),
        Route("GET", "/api/v2/users", "buscar usuarios"),
    )
