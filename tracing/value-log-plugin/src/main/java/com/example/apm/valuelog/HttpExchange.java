package com.example.apm.valuelog;

import com.example.apm.valuelog.ValueLogConfig.Plugin;
import org.apache.coyote.Request;
import org.apache.coyote.Response;
import org.apache.tomcat.util.buf.MessageBytes;
import org.apache.tomcat.util.http.MimeHeaders;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 一次 HTTP 请求的完整内容。读写请求体时旁路复制一份，不会多读，也不改变业务读到的内容；请求结束时写成一条日志。
 *
 * <p>异步请求会在其他线程上写响应，因此读写都要加锁。
 */
final class HttpExchange {
    private static final String[] TEXT_TYPES =
        {"text/", "json", "xml", "x-www-form-urlencoded", "javascript", "graphql", "yaml"};

    private final ValueLog log = new ValueLog("HTTP");
    private final Body received = new Body();
    private final Body sent = new Body();

    synchronized void received(Request request, ByteBuffer data) {
        received.append(request.getContentType(), data);
    }

    synchronized void sent(Response response, ByteBuffer data) {
        sent.append(response.getContentType(), data);
    }

    synchronized void finish(Request request) {
        Response response = request.getResponse();
        log.finish(request.method() + " " + request.requestURI(), () -> {
            MessageBytes query = request.queryString();
            return "{" + (query.isNull() ? "" : "query=" + Masker.INSTANCE.text(query.toString()) + ", ")
                + "headers=" + headers(request.getMimeHeaders()) + ", body=" + requestBody(request) + "}";
        }, () -> response.getStatus() + " {headers=" + headers(response.getMimeHeaders())
            + ", body=" + sent.format(response.getContentType()) + "}");
    }

    /** 业务没有读完请求体时要说明，否则会误以为客户端没有发送。 */
    private String requestBody(Request request) {
        long length = request.getContentLengthLong();
        if (received.total == 0 && (length > 0 || request.getMimeHeaders().getValue("Transfer-Encoding") != null)) {
            return "<not read by application" + (length > 0 ? ", " + length + " bytes>" : ">");
        }
        return received.format(request.getContentType())
            + (length > received.total ? "<application read " + received.total + " of " + length + " bytes>" : "");
    }

    private static String headers(MimeHeaders headers) {
        Set<String> excluded = excludedHeaders(Plugin.ValueLog.HTTP_EXCLUDE_HEADERS);
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < headers.size(); i++) {
            String name = String.valueOf(headers.getName(i)).toLowerCase(Locale.ROOT);
            if (!name.startsWith("sw8")) {
                values.merge(name, excluded.contains(name) ? "<not logged>" : String.valueOf(headers.getValue(i)),
                    (a, b) -> a.equals("<not logged>") ? a : a + ", " + b);
            }
        }
        return ValueFormat.format(values);
    }

    /** agent 会忽略空的配置值，因此用 none 表示全部记录。 */
    static Set<String> excludedHeaders(String config) {
        Set<String> names = new HashSet<>();
        Collections.addAll(names, config.toLowerCase(Locale.ROOT).trim().split("\\s*,\\s*"));
        return names;
    }

    static final class Body {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private long total;

        /** 不移动 data 的位置，业务随后还要使用它。文件等非文本内容只计大小。 */
        void append(String contentType, ByteBuffer data) {
            int length = data.remaining();
            total += length;
            int max = Plugin.ValueLog.MAX_TOTAL_LENGTH;
            int keep = max <= 0 ? length : Math.min(length, max - bytes.size());
            if (keep > 0 && isTextType(contentType)) {
                byte[] copy = new byte[keep];
                data.duplicate().get(copy);
                bytes.write(copy, 0, keep);
            }
        }

        String format(String contentType) {
            if (total == 0) {
                return "<empty>";
            }
            boolean truncated = bytes.size() < total;
            String text = bytes.size() == 0 ? null : decode(bytes.toByteArray(), charset(contentType), truncated);
            if (text == null) {
                return "<" + total + " bytes" + (contentType == null ? "" : " " + contentType) + ">";
            }
            return Masker.INSTANCE.text(text) + (truncated ? "...(" + total + " bytes)" : "");
        }
    }

    static boolean isTextType(String contentType) {
        if (contentType == null) {
            return true;    // 没有声明类型，由 decode 根据内容判断
        }
        String type = contentType.toLowerCase(Locale.ROOT);
        for (String text : TEXT_TYPES) {
            if (type.contains(text)) {
                return !type.startsWith("multipart/");
            }
        }
        return false;
    }

    static Charset charset(String contentType) {
        int start = contentType == null ? -1 : contentType.toLowerCase(Locale.ROOT).indexOf("charset=");
        if (start >= 0) {
            try {
                return Charset.forName(contentType.substring(start + 8).split(";")[0].replace("\"", "").trim());
            } catch (IllegalArgumentException e) {
                // 不认识的字符集，按默认处理
            }
        }
        return StandardCharsets.UTF_8;
    }

    /** 不是文本（如压缩过的内容）时返回 null。截断时末尾可能有半个字符，忽略它。 */
    static String decode(byte[] bytes, Charset charset, boolean truncated) {
        CharBuffer text = CharBuffer.allocate((int) (bytes.length * (double) charset.newDecoder().maxCharsPerByte()) + 1);
        if (charset.newDecoder().decode(ByteBuffer.wrap(bytes), text, !truncated).isError()) {
            return null;
        }
        text.flip();
        return text.chars().anyMatch(c -> c < ' ' && c != '\n' && c != '\r' && c != '\t') ? null : text.toString();
    }
}
