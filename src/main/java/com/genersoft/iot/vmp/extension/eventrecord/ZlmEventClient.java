package com.genersoft.iot.vmp.extension.eventrecord;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.genersoft.iot.vmp.media.bean.MediaServer;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpRange;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 事件录像使用独立的 ZLM 任务接口，不启停同一路流的普通 MP4 录像。 */
@Slf4j
@Component
@ConditionalOnProperty(name = "event-record.enabled", havingValue = "true")
class ZlmEventClient {
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    // 任务不允许自动重放；密钥仅放在服务端表单中，不跟随重定向。
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS).retryOnConnectionFailure(false)
            .followRedirects(false).followSslRedirects(false).build();

    private Request.Builder request(MediaServer node, String action, FormBody.Builder params) {
        HttpUrl url = new HttpUrl.Builder().scheme("http").host(node.getIp()).port(node.getHttpPort())
                .addPathSegments("index/api/" + action).build();
        return new Request.Builder().url(url).post(params.add("secret", node.getSecret()).build());
    }

    /**
     * @param backMs 从 ZLM 收到请求的时刻向前回溯的毫秒数
     * @param forwardMs 仍需录制的毫秒数
     * @return 仅当 ZLM 明确拒绝时返回 false，受理后仍需核验实际文件
     * @throws IOException 无法确认受理结果，调用方不能直接重发
     */
    boolean submit(LiveSourceResolver.Source live, String path, long backMs, long forwardMs) throws IOException {
        FormBody.Builder form = new FormBody.Builder().add("vhost", "__defaultVhost__")
                .add("app", live.app()).add("stream", live.stream()).add("path", path)
                .add("back_ms", Long.toString(backMs)).add("forward_ms", Long.toString(forwardMs));
        try (Response response = client.newCall(request(live.node(), "startRecordTask", form).build()).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("unknown submission");
            }
            JSONObject root = JSON.parseObject(response.body().string());
            if (root == null || root.getInteger("code") == null) {
                throw new IOException("unknown response");
            }
            if (root.getIntValue("code") != 0) {
                // 错误消息可能包含节点文件路径，日志只保留返回码。
                log.warn("[事件录像] ZLM 拒绝录制, nodeId={}, code={}", live.node().getId(), root.getIntValue("code"));
                return false;
            }
            JSONObject data = root.getJSONObject("data");
            if (data == null || !path.equals(data.getString("path"))) {
                throw new IOException("unconfirmed path");
            }
            return true;
        }
    }

    private Response download(MediaServer node, String path, long start, long end) throws IOException {
        Request req = request(node, "downloadFile", new FormBody.Builder().add("file_path", path))
                .header("Range", "bytes=" + start + "-" + end).header("Accept-Encoding", "identity").build();
        return client.newCall(req).execute();
    }

    /** 在读取响应体之前核对区间，避免将错误页或整个视频文件载入内存。 */
    private long validateRange(Response response, long start, long end) throws IOException {
        Matcher match = RANGE.matcher(response.header("Content-Range", ""));
        if (response.code() != 206 || response.body() == null || !match.matches()) {
            throw new IOException("range unavailable");
        }
        long total = Long.parseLong(match.group(3));
        long last = Math.min(end, total - 1);
        if (last < start || Long.parseLong(match.group(1)) != start || Long.parseLong(match.group(2)) != last
                || response.body().contentLength() != last - start + 1) {
            throw new IOException("wrong range");
        }
        return total;
    }

    Mp4Probe.Result inspect(MediaServer node, String path) throws IOException {
        return Mp4Probe.inspect(offset -> {
            long end = Math.addExact(offset, 63);
            try (Response response = download(node, path, offset, end)) {
                long total = validateRange(response, offset, end);
                return new Mp4Probe.Block(total, response.body().bytes());
            }
        });
    }

    // 下载仅使用数据库中的节点和路径。返回单区间，浏览器可拖动进度条。
    void play(MediaServer node, EventRecord row, String range, HttpServletResponse out) throws IOException {
        long total = row.getFileBytes();
        long start = 0;
        long end = total - 1;
        if (range != null) {
            try {
                List<HttpRange> ranges = HttpRange.parseRanges(range);
                if (ranges.size() != 1) {
                    throw new IllegalArgumentException();
                }
                start = ranges.getFirst().getRangeStart(total);
                end = ranges.getFirst().getRangeEnd(total);
                if (start < 0 || start > end || end >= total) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                out.setStatus(416);
                out.setHeader("Content-Range", "bytes */" + total);
                return;
            }
        }
        try (Response response = download(node, row.getFilePath(), start, end)) {
            if (validateRange(response, start, end) != total) {
                throw new IOException("file size changed");
            }
            out.setHeader("Accept-Ranges", "bytes");
            out.setHeader("Cache-Control", "private, no-store");
            out.setContentType("video/mp4");
            out.setContentLengthLong(end - start + 1);
            if (range != null) {
                out.setStatus(206);
                out.setHeader("Content-Range", response.header("Content-Range"));
            }
            log.debug("[事件录像] 读取片段, recordId={}, start={}, end={}", row.getRecordId(), start, end);
            response.body().byteStream().transferTo(out.getOutputStream());
        }
    }
}
