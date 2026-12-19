package com.uesteibar.zirkular.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlTest {
    @Test
    fun `a typed host without a scheme means plain http`() {
        assertEquals("http://10.0.2.2:4000", ServerUrl.parse(" 10.0.2.2:4000/ ", assumeHttp = true))
        assertEquals("https://zk.example.test", ServerUrl.parse("HTTPS://zk.example.test/", assumeHttp = true))
    }

    @Test
    fun `turns down what is not a server address`() {
        assertNull(ServerUrl.parse("", assumeHttp = true))
        assertNull(ServerUrl.parse("ftp://zk.example.test", assumeHttp = true))
        assertNull(ServerUrl.parse("http://", assumeHttp = true))
        assertNull(ServerUrl.parse("http://zk.example.test/?x=1", assumeHttp = true))
    }
}
