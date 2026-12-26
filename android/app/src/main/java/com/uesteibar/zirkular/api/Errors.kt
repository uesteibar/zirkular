package com.uesteibar.zirkular.api

import java.io.IOException

/** The server answered with an error status; [message] is its own, meant for people. */
class ApiException(val status: Int, val code: String, message: String) : IOException(message) {
    val unauthorized: Boolean get() = status == 401

    /** The server is older than what was asked of it: it has no such route, rather than no such project or member. */
    val isMissingEndpoint: Boolean get() = status == 404 && (code.isEmpty() || message == NO_SUCH_ENDPOINT)
}

/** What every server says of an `/api` route it does not have (src/server.rs `api_not_found`). */
private const val NO_SUCH_ENDPOINT = "no such endpoint"

const val SERVER_UNREACHABLE = "The server can't be reached"

/** What a proxy answers for a server that is away (`GATEWAY` in `web/src/api.ts`). */
private val GATEWAY = setOf(502, 503, 504)

/** A gateway's own answer, with no error of the server in it: the server never spoke, as with no answer at all. */
fun isGatewayAnswer(status: Int, error: Any?): Boolean = error == null && status in GATEWAY

/** No answer from the server: wrong address, not on the network, or it is down. */
class UnreachableException(message: String, cause: Throwable?) : IOException(message, cause) {
    constructor(cause: Throwable) : this(cause.message ?: SERVER_UNREACHABLE, cause)
}
