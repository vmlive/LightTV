package cn.ihoop.lighttv;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import fi.iki.elonen.NanoHTTPD;

final class PairingServer extends NanoHTTPD {
    interface Submission {
        void received(URI uri);
    }

    private final String host;
    private final String path = "/" + UUID.randomUUID().toString();
    private final long deadline = System.nanoTime() + 300_000_000_000L;
    private final AtomicBoolean used = new AtomicBoolean();
    private final Submission submission;

    PairingServer(String host, Submission submission) {
        super(host, 0);
        this.host = host;
        this.submission = submission;
    }

    String address() {
        return "http://" + host + ":" + getListeningPort() + path;
    }

    @Override
    public Response serve(IHTTPSession session) {
        String authority = host + ":" + getListeningPort();
        String origin = session.getHeaders().get("origin");
        if (!authority.equals(session.getHeaders().get("host"))
                || (origin != null && !("http://" + authority).equals(origin))) {
            return page(Response.Status.FORBIDDEN, "请从电视二维码打开配对页面。");
        }
        if (!path.equals(session.getUri()) || session.getQueryParameterString() != null) {
            return page(Response.Status.NOT_FOUND, "链接无效，请重新扫描电视端二维码。");
        }
        if (System.nanoTime() - deadline >= 0 || used.get()) {
            return page(Response.Status.GONE, "本次配对已结束，请回到电视重新扫码。");
        }
        if (session.getMethod() == Method.GET) {
            return page(Response.Status.OK, "<form method='post'>"
                    + "<label for='url'>M3U 频道列表地址</label>"
                    + "<input id='url' name='url' type='url' placeholder='https://…' "
                    + "required maxlength='2048' autocapitalize='off' autocomplete='off'>"
                    + "<button>发送到电视</button></form>");
        }
        if (session.getMethod() != Method.POST) {
            return page(Response.Status.METHOD_NOT_ALLOWED, "请从电视二维码打开配对页面。");
        }
        try {
            String type = session.getHeaders().get("content-type");
            long length = Long.parseLong(session.getHeaders().get("content-length"));
            if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")
                    || length <= 0 || length > 8192) {
                return page(Response.Status.BAD_REQUEST, "提交格式无效。");
            }
            session.parseBody(new HashMap<>());
            List<String> values = session.getParameters().get("url");
            URI uri = values != null && values.size() == 1 ? playlistUri(values.get(0)) : null;
            if (uri == null) return page(Response.Status.BAD_REQUEST, "请输入有效的 HTTP 或 HTTPS M3U 地址。");
            if (System.nanoTime() - deadline >= 0 || !used.compareAndSet(false, true)) {
                return page(Response.Status.GONE, "本次配对已结束。");
            }
            submission.received(uri);
            return page(Response.Status.OK, "地址已发送，电视正在验证频道列表。请查看电视。");
        } catch (IOException | ResponseException | NumberFormatException ignored) {
            return page(Response.Status.BAD_REQUEST, "无法读取提交内容。");
        }
    }

    static URI playlistUri(String value) {
        if (value == null || value.length() > 2048) return null;
        try {
            URI uri = URI.create(value.trim());
            return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                    && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getPort() <= 65535 ? uri : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private Response page(Response.Status status, String body) {
        Response response = newFixedLengthResponse(status, "text/html; charset=utf-8",
                "<!doctype html><html lang='zh-CN'><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1'>"
                + "<title>LightTV 配对</title>"
                + "<style>body{font:18px system-ui,sans-serif;margin:48px auto;padding:0 20px;max-width:480px;color:#152535}"
                + "input,button{box-sizing:border-box;width:100%;padding:14px;margin-top:12px;font:inherit}"
                + "button{border:0;background:#147d70;color:white;border-radius:8px}</style>"
                + "<h1>LightTV</h1>" + body + "</html>");
        response.addHeader("Cache-Control", "no-store");
        response.addHeader("Referrer-Policy", "no-referrer");
        response.addHeader("Content-Security-Policy",
                "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'");
        response.addHeader("X-Content-Type-Options", "nosniff");
        return response;
    }
}
