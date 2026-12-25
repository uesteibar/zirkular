package com.uesteibar.zirkular.replica

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException

/**
 * A server on the test's own clock: a request is out until the test answers it. With real sockets the clock of
 * `runTest` runs on while a request is out, and every limit on the wait passes at once.
 */
class FakeHttp : OkHttpClient() {
    class Sent(val request: Request, private val call: Call, private val callback: Callback) {
        val method: String = request.method

        /** The path and the query. */
        val target: String = request.url.encodedPath + request.url.encodedQuery?.let { "?$it" }.orEmpty()
        val body: String = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()

        fun answer(body: String = """{"events":[]}""", code: Int = 200) = callback.onResponse(
            call,
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build(),
        )

        fun refuse(status: Int, code: String, message: String) = answer("""{"error":{"code":"$code","message":"$message"}}""", status)

        fun loseConnection() = callback.onFailure(call, IOException("offline"))

        override fun toString() = "$method $target $body".trim()
    }

    val sent = mutableListOf<Sent>()

    /** What happens to each request as it arrives: by default it waits. */
    var onRequest: (Sent) -> Unit = {}

    override fun newCall(request: Request): Call = FakeCall(super.newCall(request))

    private inner class FakeCall(private val real: Call) : Call by real {
        override fun enqueue(responseCallback: Callback) {
            val request = Sent(real.request(), this, responseCallback)
            sent += request
            onRequest(request)
        }
    }
}
