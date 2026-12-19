package com.uesteibar.zirkular.api

import java.io.IOException

/** The server answered with an error status; [message] is its own, meant for people. */
class ApiException(val status: Int, val code: String, message: String) : IOException(message) {
    val unauthorized: Boolean get() = status == 401
}

/** No answer from the server: wrong address, not on the network, or it is down. */
class UnreachableException(cause: Throwable) : IOException(cause.message ?: "The server can't be reached", cause)
