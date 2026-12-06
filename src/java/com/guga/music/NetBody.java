package com.guga.music;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 对解压后的响应体计数，超限时在读取阶段终止。流由调用方关闭。 */
final class NetBody {
    private NetBody() {}

    static String readUtf8(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] buffer = new byte[8192];
        int remaining = limit;
        int count;
        while ((count = in.read(buffer, 0, Math.min(buffer.length, remaining + 1))) != -1) {
            if (count > remaining) throw new IOException("响应内容过长");
            out.write(buffer, 0, count);
            remaining -= count;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
