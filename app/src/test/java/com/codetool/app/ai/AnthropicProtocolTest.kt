package com.codetool.app.ai

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/**
 * 协议回归测试：用本机最小 HTTP 服务验证「测试连接 / 获取模型」实际发出的请求。
 * 不依赖真实服务商 Key，也不访问外网。
 *
 * 不用 MockWebServer：它的 shutdown 在 HttpURLConnection 场景下会等连接队列超时。
 * 这里每个响应都带 Connection: close，测试结束直接关 ServerSocket，确定性退出。
 */
class AnthropicProtocolTest {

    private data class Req(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class Resp(val code: Int, val body: String, val contentType: String = "application/json")

    private class RawHttpServer(private val handler: (Req) -> Resp) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port: Int get() = socket.localPort
        private val thread = Thread {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { handle(it) }
                } catch (_: Throwable) {
                    break
                }
            }
        }.apply { isDaemon = true; start() }

        private fun handle(s: Socket) {
            val reader = s.getInputStream().bufferedReader(Charsets.UTF_8)
            val line = reader.readLine() ?: return
            val parts = line.split(' ')
            if (parts.size < 2) return
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val l = reader.readLine() ?: break
                if (l.isEmpty()) break
                val i = l.indexOf(':')
                if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
            }
            val body = if (headers["transfer-encoding"]?.contains("chunked") == true) {
                readChunked(reader)
            } else {
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                val buf = CharArray(len)
                var off = 0
                while (off < len) {
                    val n = reader.read(buf, off, len - off)
                    if (n < 0) break
                    off += n
                }
                String(buf, 0, off)
            }
            val resp = handler(Req(parts[0], parts[1], headers, body))
            val bytes = resp.body.toByteArray(Charsets.UTF_8)
            val out = s.getOutputStream()
            out.write(
                ("HTTP/1.1 ${resp.code} X\r\n" +
                    "Content-Type: ${resp.contentType}\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
            )
            out.write(bytes)
            out.flush()
        }

        private fun readChunked(r: BufferedReader): String {
            val sb = StringBuilder()
            while (true) {
                val sizeLine = r.readLine() ?: break
                val size = sizeLine.trim().substringBefore(';').toIntOrNull(16) ?: break
                if (size == 0) {
                    r.readLine()
                    break
                }
                val buf = CharArray(size)
                var off = 0
                while (off < size) {
                    val n = r.read(buf, off, size - off)
                    if (n < 0) break
                    off += n
                }
                sb.append(buf, 0, off)
                r.readLine()
            }
            return sb.toString()
        }

        override fun close() {
            runCatching { socket.close() }
            thread.join(2000)
        }
    }

    private lateinit var server: RawHttpServer

    @Before
    fun setUp() {
        // 禁用全局 keep-alive，避免 JVM 复用连接影响下一个请求的抓取。
        System.setProperty("http.keepAlive", "false")
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun start(handler: (Req) -> Resp) {
        server = RawHttpServer(handler)
    }

    private fun base(): String = "http://127.0.0.1:${server.port}/v1"

    private fun model(provider: String) = AiModelManager.Model(
        provider = provider,
        modelId = "claude-test",
        apiKey = "sk-ant-test",
        baseUrl = base(),
    )

    @Test
    fun fetchModels_anthropic_usesXApiKeyAndVersion() {
        val req = AtomicReference<Req>()
        start { r ->
            req.set(r)
            Resp(200, """{"data":[{"id":"claude-test","display_name":"Claude Test","type":"model"}]}""")
        }
        val result = AiModelManager.fetchModels(model("anthropic"))
        assertEquals("", result.error)
        assertEquals(listOf("claude-test"), result.models.map { it.id })

        val r = req.get()!!
        assertEquals("GET", r.method)
        assertEquals("/v1/models", r.path)
        assertEquals("sk-ant-test", r.headers["x-api-key"])
        assertEquals("2023-06-01", r.headers["anthropic-version"])
        // 关键：不能再发 OpenAI 的 Bearer，否则官方 endpoint 401
        assertNull(r.headers["authorization"])
    }

    @Test
    fun testModel_anthropic_fallsBackToMessages() {
        val probe = AtomicReference<Req>()
        val chat = AtomicReference<Req>()
        start { r ->
            if (r.path.endsWith("/models")) {
                probe.set(r)
                Resp(404, """{"error":"not found"}""")
            } else {
                chat.set(r)
                Resp(
                    200,
                    """{"id":"msg_1","type":"message","role":"assistant",""" +
                        """"content":[{"type":"text","text":"ok"}],""" +
                        """"model":"claude-test","stop_reason":"end_turn",""" +
                        """"usage":{"input_tokens":1,"output_tokens":1}}"""
                )
            }
        }
        val out = AiModelManager.testModel(model("anthropic"))
        assertTrue("应成功，实际：$out", out.startsWith("✓"))
        assertTrue("应显示 Anthropic 协议，实际：$out", out.contains("Anthropic"))

        val p = probe.get()!!
        assertEquals("GET", p.method)
        assertEquals("/v1/models", p.path)

        val c = chat.get()!!
        assertEquals("POST", c.method)
        assertEquals("/v1/messages", c.path)
        assertEquals("sk-ant-test", c.headers["x-api-key"])
        assertEquals("2023-06-01", c.headers["anthropic-version"])
        assertNull(c.headers["authorization"])
        assertTrue("body 缺 max_tokens：${c.body}", c.body.contains("\"max_tokens\""))
        assertTrue("body 缺 messages：${c.body}", c.body.contains("\"messages\""))
        assertTrue("body 缺 model：${c.body}", c.body.contains("claude-test"))
    }

    @Test
    fun testModel_openAiCompatible_keepsBearerAndChatCompletions() {
        val chat = AtomicReference<Req>()
        start { r ->
            if (r.path.endsWith("/models")) {
                Resp(404, """{"error":"not found"}""")
            } else {
                chat.set(r)
                Resp(200, """{"id":"chatcmpl-1","choices":[]}""")
            }
        }
        val m = AiModelManager.Model(
            provider = "openai",
            modelId = "gpt-test",
            apiKey = "sk-test",
            baseUrl = base(),
        )
        val out = AiModelManager.testModel(m)
        assertTrue("应成功，实际：$out", out.startsWith("✓"))

        val c = chat.get()!!
        assertEquals("/v1/chat/completions", c.path)
        assertEquals("Bearer sk-test", c.headers["authorization"])
        assertNull(c.headers["x-api-key"])
    }
}
