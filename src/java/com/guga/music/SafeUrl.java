package com.guga.music;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * 外部 URL 的安全访问层（CWE-918 / SSRF 防护）。
 *
 * <p>歌单导入会让 App 请求用户粘贴的分享链接，其中汽水分支还会跟随短链重定向。
 * 若不校验，形如 {@code http://192.168.1.1/?x=qishui} 或
 * {@code http://127.0.0.1:8080/qishui} 的链接（只要字符串里含 "qishui" 就会被
 * PlaylistImport.detect 识别为汽水平台）就能让 App 探测本机端口、局域网设备、
 * 以及云环境的 169.254.169.254 元数据服务；合法短链被 302 到内网也是同一类绕过。
 *
 * <p>本类统一做三件事：
 * <ol>
 *   <li>scheme 只允许 http/https；</li>
 *   <li>宿主既不能是 IP 字面量（含 2130706433 这类整数写法），解析后的所有地址
 *       也不能落在回环/私有/链路本地/CGNAT/组播/保留网段；</li>
 *   <li>禁止 HttpURLConnection 自动跟随重定向，改为逐跳校验，最多 5 跳。</li>
 * </ol>
 *
 * <p>不限制端口、不做域名白名单：音乐平台短链会用到各种跳转域名，白名单容易
 * 误伤正常分享链接；而内网/本机访问已被上面的地址校验挡住。
 */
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
            throw new IllegalArgumentException("malformed URL: " + s, e);
        }
        String scheme = u.getProtocol() == null ? "" : u.getProtocol().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme))
            throw new IllegalArgumentException("scheme not allowed: " + scheme);

        String host = u.getHost();
        if (host == null || host.isEmpty()) throw new IllegalArgumentException("missing host");
        host = host.toLowerCase(Locale.ROOT);
        // DNS 绝对域名允许以点结尾（music.163.com.）；去掉尾点再做判断
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || "localhost".equals(host) || host.endsWith(".localhost"))
            throw new IllegalArgumentException("host not allowed: " + host);

        // IP 字面量先挡在 DNS 之前（2130706433 = 127.0.0.1、0x7f000001 同理）
        if (isIpLiteral(host)) throw new IllegalArgumentException("IP literal not allowed: " + host);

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

    private static boolean isIpLiteral(String host) {
        if (host.matches("[0-9]+(\\.[0-9]+)*")) return true;  // 十进制整数写法 / 点分四段
        if (host.startsWith("0x")) return true;               // 0x7f000001
        if (host.indexOf(':') >= 0 || host.startsWith("[")) return true;  // IPv6
        return false;
    }

    /**
     * 私有/特殊网段黑名单。InetAddress 自带的 isSiteLocalAddress() 只覆盖 RFC1918 的
     * 10/8 与 172.16/12，192.168/16 在 Java 里算 link-local；CGNAT、100.64/10、
     * 192.0.0.0/24、198.18/15 等都要手工补。
     */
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
            if (b0 == 0) {
                boolean allZero = true;
                for (int i = 0; i < 16; i++) if (ip[i] != 0) { allZero = false; break; }
                if (allZero) return true;                       // ::
                if ((ip[15] & 0xff) == 1) return true;          // ::1
            }
            if ((b0 & 0xfe) == 0xfc) return true;               // fc00::/7 ULA
            if (b0 == 0xfe && (b1 & 0xc0) == 0x80) return true; // fe80::/10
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
            next = new URL(new URL(current), loc);
        } catch (Exception e) {
            return null;
        }
        String scheme = next.getProtocol() == null ? "" : next.getProtocol().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
        check(next.toString());   // 指向内网时抛异常
        return next.toString();
    }

    /** 安全版 resolveFinalUrl：任何失败都返回当前 URL，保持调用方原有容错语义。 */
    public static String resolveFinal(String raw, int maxRedirects, int timeout, String ua) {
        String cur = raw;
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
        if (raw == null || raw.isEmpty()) throw new IllegalArgumentException("empty URL");
        String cur = raw;
        for (int i = 0; i <= maxRedirects; i++) {
            HttpURLConnection c = open(cur, connectTimeout, readTimeout, ua, referer);
            InputStream in = null;
            try {
                int code = c.getResponseCode();
                String next = nextRedirect(c, cur);
                if (next != null) { cur = next; continue; }
                if (code != 200) throw new Exception("HTTP " + code);
                in = c.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), "UTF-8");
            } finally {
                if (in != null) try { in.close(); } catch (Exception ignored) {}
                c.disconnect();
            }
        }
        throw new Exception("too many redirects");
    }
}
