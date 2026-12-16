package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原生下载完整性校验（2026-11-14 任务 988369 事故回归）：
 * CDN 断流时 HttpURLConnection 可能静默 EOF 返回 -1，旧实现把半截文件当完整源，
 * 结果 56 分钟视频只转写了前 2 分半。这里用裸 socket 服务端复现「定长响应提前断开」。
 */
class BilibiliDownloadTest {

    private static final int TOTAL = 4000;
    /** 每次断流前写出的字节数 */
    private static final int CHUNK = 1200;

    @TempDir
    Path tmp;

    private ServerSocket socketServer;
    private HttpServer chunkedServer;

    @AfterEach
    void stop() throws IOException {
        if (socketServer != null) {
            socketServer.close();
        }
        if (chunkedServer != null) {
            chunkedServer.stop(0);
        }
    }

    /**
     * 裸 socket：首包（或 supportRange=false 的每包）只写 CHUNK 字节就直接关连接 = 真断流；
     * supportRange=true 时带 Range 的续传请求把剩余字节一次写全。
     */
    private String startTruncatingServer(boolean supportRange) throws IOException {
        socketServer = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (!socketServer.isClosed()) {
                try (Socket s = socketServer.accept()) {
                    String req = readHeaders(s.getInputStream());
                    long from = 0;
                    int i = req.indexOf("Range: bytes=");
                    if (supportRange && i >= 0) {
                        int dash = req.indexOf('-', i);
                        from = Long.parseLong(req.substring(i + 13, dash).trim());
                    }
                    byte[] body = "0123456789".repeat(TOTAL / 10).getBytes(StandardCharsets.US_ASCII);
                    OutputStream out = s.getOutputStream();
                    if (from > 0) {
                        out.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + from + "-"
                                + (TOTAL - 1) + "/" + TOTAL + "\r\nContent-Length: " + (TOTAL - from)
                                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        out.write(body, (int) from, TOTAL - (int) from);
                    } else {
                        out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + TOTAL
                                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        out.write(body, 0, CHUNK);
                    }
                    out.flush();
                } catch (Exception ignored) {
                    // 客户端提前关闭等情况忽略，继续等下一个请求
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return "http://127.0.0.1:" + socketServer.getLocalPort() + "/audio.m4s";
    }

    private static String readHeaders(InputStream raw) throws IOException {
        BufferedInputStream in = new BufferedInputStream(raw);
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            sb.append((char) c);
            if (sb.length() >= 4 && sb.indexOf("\r\n\r\n") == sb.length() - 4) {
                break;
            }
        }
        return sb.toString();
    }

    private BilibiliClient client() {
        return new BilibiliClient(null, new ObjectMapper());
    }

    @Test
    void resumesAfterSilentEof() throws IOException {
        String url = startTruncatingServer(true);
        Path out = tmp.resolve("source.m4a");
        AtomicLong lastPct = new AtomicLong(-1);

        client().doDownloadToFile(url, out, null, TOTAL, p -> lastPct.set((long) p), null);

        assertEquals(TOTAL, Files.size(out), "断流后应通过 Range 续传补齐完整字节");
        assertTrue(lastPct.get() > 0, "续传过程应上报进度");
    }

    @Test
    void rejectsIncompleteWhenServerIgnoresRange() throws IOException {
        String url = startTruncatingServer(false);
        Path out = tmp.resolve("source.m4a");

        BizException e = assertThrows(BizException.class,
                () -> client().doDownloadToFile(url, out, null, TOTAL, null, null));

        assertTrue(e.getMessage().contains("下载不完整"),
                "补不齐必须显式失败，不能把半截文件当完整源: " + e.getMessage());
    }

    @Test
    void unknownLengthEofCountsAsComplete() throws IOException {
        // 无 Content-Length（chunked）时读到 EOF 即完成，不做字节校验
        chunkedServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        chunkedServer.createContext("/chunked", ex -> {
            ex.sendResponseHeaders(200, 0);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(new byte[777]);
            }
        });
        chunkedServer.start();
        Path out = tmp.resolve("source.m4a");

        client().doDownloadToFile("http://127.0.0.1:" + chunkedServer.getAddress().getPort() + "/chunked",
                out, null, 0, null, null);

        assertEquals(777, Files.size(out));
    }

    @Test
    void rotatesToBackupUrlWhenPrimaryKeepsTruncating() throws IOException {
        // 主链每次只发 1200 字节就断，备用链完整——应轮换到备用链并以 Range 接力补齐
        socketServer = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (!socketServer.isClosed()) {
                try (Socket s = socketServer.accept()) {
                    String req = readHeaders(s.getInputStream());
                    long from = 0;
                    int i = req.indexOf("Range: bytes=");
                    if (i >= 0) {
                        int dash = req.indexOf('-', i);
                        from = Long.parseLong(req.substring(i + 13, dash).trim());
                    }
                    byte[] body = "0123456789".repeat(TOTAL / 10).getBytes(StandardCharsets.US_ASCII);
                    OutputStream out = s.getOutputStream();
                    out.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + from + "-"
                            + (TOTAL - 1) + "/" + TOTAL + "\r\nContent-Length: " + (TOTAL - from)
                            + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    int writable = req.startsWith("GET /bad") ? (int) Math.min(CHUNK, TOTAL - from) : (int) (TOTAL - from);
                    out.write(body, (int) from, writable);
                    out.flush();
                } catch (Exception ignored) {
                }
            }
        });
        t.setDaemon(true);
        t.start();
        String base = "http://127.0.0.1:" + socketServer.getLocalPort();
        Path out = tmp.resolve("source.m4a");

        client().doDownloadToFile(java.util.List.of(base + "/bad", base + "/good"),
                out, null, TOTAL, null, null);

        assertEquals(TOTAL, Files.size(out), "主链反复断流时应轮换备用链补齐");
    }

    @Test
    void mcdnHostsSortedLast() {
        java.util.List<String> sorted = BilibiliClient.stableHostsFirst(java.util.List.of(
                "https://xy1.mcdn.bilivideo.cn:8082/v1/a.m4s",
                "https://upos-sz-mirrorbd.bilivideo.com/upgcxcode/a.m4s",
                "https://cn-hbwh-cm-01-01.bilivideo.com/upgcxcode/a.m4s"));
        assertEquals("https://upos-sz-mirrorbd.bilivideo.com/upgcxcode/a.m4s", sorted.get(0));
        assertEquals("https://cn-hbwh-cm-01-01.bilivideo.com/upgcxcode/a.m4s", sorted.get(1));
        assertEquals("https://xy1.mcdn.bilivideo.cn:8082/v1/a.m4s", sorted.get(2));
    }
}
