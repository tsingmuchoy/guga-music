package com.guga.music;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Locale;

/** 歌单导入只访问已知音乐平台；每次连接和重定向都重新校验目标。 */
public final class SafeUrl {

    private SafeUrl() {}

    public static final int MAX_REDIRECTS = 5;

    /** 校验 URL 只能指向公网 http(s) 目标。失败一律抛异常，绝不静默放行。 */
    public static URL check(String raw) throws Exception {
        if (raw == null || raw.trim().isEmpty()) throw new IllegalArgumentException("empty URL");
        String s = raw.trim();
        URL u;
        try {
            u = new URL(s);
        } catch (Exception e) {
            throw new IllegalArgumentException("歌单链接格式有误", e);
        }
        u = playlistTarget(u);

        String host = u.getHost().toLowerCase(Locale.ROOT);
        InetAddress[] addrs;
        try {
            addrs = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("cannot resolve host: " + host, e);
        }
        if (addrs == null || addrs.length == 0)
            throw new IllegalArgumentException("no address for host: " + host);
        for (InetAddress a : addrs) {
            if (isBlocked(a))
                throw new IllegalArgumentException(
                        "host resolves to non-public address: " + host + " -> " + a.getHostAddress());
        }
        return u;
    }

    // 只信任支持的服务品牌，不给粘贴的分享文字开放任意目的地。
    // suffix 前必须有域名分隔符；拒绝 userinfo、非常规端口和 IP 字面量。
    static URL playlistTarget(URL url) throws Exception {
        String scheme = url.getProtocol().toLowerCase(Locale.ROOT);
        int port = url.getPort();
        if ((!scheme.equals("https") && !scheme.equals("http"))
                || (port != -1 && port != (scheme.equals("https") ? 443 : 80))
                || url.getUserInfo() != null) throw new IllegalArgumentException("歌单链接不受支持");
        String host = url.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (playlistProvider(host) == null) throw new IllegalArgumentException("歌单链接域名不受支持");
        String file = url.getFile() + (url.getRef() == null ? "" : "#" + url.getRef());
        return new URL("https", host, file);
    }

    private static String playlistProvider(String host) {
        if (hostUnder(host, "163.com")) return "netease";
        if (hostUnder(host, "qq.com")) return "qq";
        if (hostUnder(host, "kugou.com")) return "kugou";
        if (hostUnder(host, "kuwo.cn")) return "kuwo";
        if (hostUnder(host, "douyin.com") || hostUnder(host, "qishui.com")) return "qishui";
        return null;
    }

    private static boolean hostUnder(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static boolean isBlocked(InetAddress a) {
        if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isAnyLocalAddress() || a.isMulticastAddress()) return true;
        byte[] ip = a.getAddress();
        if (ip.length == 4) return isBlockedV4(ip[0] & 0xff, ip[1] & 0xff, ip[2] & 0xff);
        if (ip.length == 16) {
            // IPv4-mapped ::ffff:a.b.c.d 要按 IPv4 再判一次
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (ip[i] != 0) { mapped = false; break; }
            if (mapped && (ip[10] & 0xff) == 0xff && (ip[11] & 0xff) == 0xff)
                return isBlockedV4(ip[12] & 0xff, ip[13] & 0xff, ip[14] & 0xff);
            int b0 = ip[0] & 0xff, b1 = ip[1] & 0xff;
            if ((b0 & 0xe0) != 0x20) return true;             // 只接收 IPv6 global unicast
            if ((b0 & 0xfe) == 0xfc) return true;               // fc00::/7 ULA
            if (b0 == 0xfe && (b1 & 0xc0) == 0x80) return true; // fe80::/10
            // 2001:db8::/32 文档保留、2001::/32 Teredo、2002::/16 6to4、
            // 64:ff9b::/96 NAT64：可能内嵌 IPv4 或不可路由，统一拒绝
            if (b0 == 0x20 && b1 == 0x01 && (ip[2] & 0xff) == 0x0d && (ip[3] & 0xff) == 0xb8) return true;
            if (b0 == 0x20 && b1 == 0x01 && (ip[2] & 0xff) == 0x00 && (ip[3] & 0xff) == 0x00) return true;
            if (b0 == 0x20 && b1 == 0x02) return true;
            if (b0 == 0x00 && b1 == 0x64 && (ip[2] & 0xff) == 0xff && (ip[3] & 0xff) == 0x9b) return true;
            return false;
        }
        return true;   // 未知地址族一律拒绝
    }

    private static boolean isBlockedV4(int a, int b, int c) {
        if (a == 0 || a == 10 || a == 127) return true;                       // 0/8 10/8 127/8
        if (a == 169 && b == 254) return true;                                // 169.254/16（含云元数据）
        if (a == 172 && b >= 16 && b <= 31) return true;                      // 172.16/12
        if (a == 192 && b == 168) return true;                                // 192.168/16
        if (a == 100 && b >= 64 && b <= 127) return true;                     // 100.64/10 CGNAT
        if (a == 192 && b == 0 && c == 0) return true;                        // 192.0.0.0/24
        if (a == 198 && (b == 18 || b == 19)) return true;                    // 198.18/15
        if (a == 192 && b == 0 && c == 2) return true;                        // 192.0.2/24 文档保留
        if (a == 198 && b == 51 && c == 100) return true;                     // 198.51.100/24 文档保留
        if (a == 203 && b == 0 && c == 113) return true;                      // 203.0.113/24 文档保留
        if (a == 192 && b == 88 && c == 99) return true;                      // 192.88.99/24 6to4 中继任播
        if (a >= 224) return true;                                            // 224/4 组播+保留
        return false;
    }

    /** 打开已校验的连接；关闭自动重定向，由调用方逐跳校验。 */
    public static HttpURLConnection open(String raw, int connectTimeout, int readTimeout,
                                         String ua, String referer) throws Exception {
        URL u = check(raw);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(connectTimeout);
        c.setReadTimeout(readTimeout);
        if (ua != null) c.setRequestProperty("User-Agent", ua);
        if (referer != null) c.setRequestProperty("Referer", referer);
        return c;
    }

    /**
     * 响应为 3xx 时返回校验通过的下一跳，否则返回 null。
     * 自定义 scheme（如 snssdk://）视为「跟随结束」返回 null 而不是抛错——
     * 保持原 HttpURLConnection 不跟随非 http(s) 重定向的行为，避免破坏短链解析。
     */
    public static String nextRedirect(HttpURLConnection c, String current) throws Exception {
        int code = c.getResponseCode();
        if (code < 300 || code >= 400 || code == 304) return null;
        String loc = c.getHeaderField("Location");
        if (loc == null || loc.isEmpty()) return null;
        URL next;
        try {
            next = new URL(new URL(current.trim()), loc);
        } catch (Exception e) {
            return null;
        }
        String scheme = next.getProtocol() == null ? "" : next.getProtocol().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
        URL target = playlistTarget(next);
        URL base;
        try {
            base = playlistTarget(new URL(current.trim()));
        } catch (Exception e) {
            throw new IllegalArgumentException("歌单链接不受支持");
        }
        String provider = playlistProvider(base.getHost().toLowerCase(Locale.ROOT));
        if (provider == null || !provider.equals(playlistProvider(target.getHost()))) {
            throw new IllegalArgumentException("歌单链接跳转到了其他平台");
        }
        return target.toString();
    }

    /** 安全版 resolveFinalUrl：任何失败都返回当前 URL，保持调用方原有容错语义。 */
    public static String resolveFinal(String raw, int maxRedirects, int timeout, String ua) {
        if (raw == null) return "";
        String cur = raw.trim();
        for (int i = 0; i <= maxRedirects; i++) {
            HttpURLConnection c = null;
            try {
                c = open(cur, timeout, timeout, ua, null);
                c.getResponseCode();
                String next = nextRedirect(c, cur);
                if (next == null) {
                    URL u = c.getURL();
                    return u == null ? cur : u.toString();
                }
                if (i == maxRedirects) return cur;
                cur = next;
            } catch (Exception e) {
                return cur;
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return cur;
    }

    /**
     * 安全版 GET：逐跳校验重定向，非 200 抛 "HTTP xxx"（与原 httpGet 一致）。
     * @return 响应体字符串，字符集固定 UTF-8（与原实现一致）
     */
    public static String get(String raw, String referer, String ua,
                             int connectTimeout, int readTimeout, int maxRedirects) throws Exception {
        if (raw == null || raw.trim().isEmpty()) throw new IllegalArgumentException("empty URL");
        String cur = raw.trim();
        for (int i = 0; i <= maxRedirects; i++) {
            HttpURLConnection c = open(cur, connectTimeout, readTimeout, ua, referer);
            InputStream in = null;
            try {
                int code = c.getResponseCode();
                String next = nextRedirect(c, cur);
                if (next != null) { cur = next; continue; }
                if (code != 200) throw new Exception("HTTP " + code);
                in = c.getInputStream();
                return NetBody.readUtf8(in, 8 * 1024 * 1024);
            } finally {
                if (in != null) try { in.close(); } catch (Exception ignored) {}
                c.disconnect();
            }
        }
        throw new Exception("too many redirects");
    }
}
