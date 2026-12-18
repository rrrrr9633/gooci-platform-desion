package com.yanwei.platform.hub;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yanwei.platform.identity.CurrentActor;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 把待办/站内信推到谷器工作台。失败不挡本系统业务。以后别的包也走这一份。
 */
@Component
public class HubNoticeClient {

    public static final String APP_ARCHIVE = "EXT_YANWEI_ARCHIVE";
    public static final String APP_QC = "EXT_YANWEI_QUALITY";
    public static final String APP_ORDER = "EXT_YANWEI_ORDER";
    public static final String APP_SHIP = "EXT_YANWEI_REPORT";

    private static final Logger LOG = LoggerFactory.getLogger(HubNoticeClient.class);

    private final ObjectMapper mapper;
    private final HttpClient http;
    private final String hubUrl;
    private final String secret;

    public HubNoticeClient(
            ObjectMapper mapper,
            @Value("${app.hub-url:}") String hubUrl,
            @Value("${app.launch-secret:}") String secret) {
        this.mapper = mapper;
        this.hubUrl = trimSlash(hubUrl);
        this.secret = secret == null ? "" : secret.trim();
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    public void upsertTodo(String appCode, String sourceId, String bizLine, String taskType,
                           String content, String handlePath) {
        Map<String, Object> body = base(appCode, sourceId);
        body.put("bizLine", nz(bizLine));
        body.put("taskType", nz(taskType));
        body.put("content", nz(content));
        body.put("handlePath", nz(handlePath));
        body.put("toGranted", true);
        post("/api/hub/notice/todo", body);
    }

    public void done(String appCode, String sourceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appCode", nz(appCode));
        body.put("sourceId", nz(sourceId));
        post("/api/hub/notice/todo/done", body);
    }

    public void inbox(String appCode, String sourceId, String content) {
        Map<String, Object> body = base(appCode, sourceId);
        body.put("content", nz(content));
        body.put("publisher", CurrentActor.name());
        body.put("toGranted", true);
        post("/api/hub/notice/inbox", body);
    }

    private Map<String, Object> base(String appCode, String sourceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appCode", nz(appCode));
        body.put("sourceId", nz(sourceId));
        body.put("enterId", CurrentActor.enterId());
        body.put("senderUid", CurrentActor.id());
        body.put("senderName", CurrentActor.name());
        return body;
    }

    private void post(String path, Map<String, Object> body) {
        if (hubUrl.isBlank() || secret.isBlank()) return;
        if (CurrentActor.enterId().isBlank()) return;
        Runnable send = () -> send(path, body);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
            return;
        }
        send.run();
    }

    private void send(String path, Map<String, Object> body) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(hubUrl + path))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json;charset=UTF-8")
                    .header("X-Gooci-Hub-Secret", secret)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() >= 400) {
                LOG.warn("上报工作台 HTTP {} {}", res.statusCode(), res.body());
                return;
            }
            if (res.body() != null && res.body().contains("\"code\":1")) {
                LOG.warn("上报工作台失败信封 {}", res.body());
            }
        } catch (Exception ex) {
            LOG.warn("上报工作台失败 {}", ex.toString());
        }
    }

    private String trimSlash(String url) {
        if (url == null) return "";
        String value = url.trim();
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }

    private String nz(String value) {
        return value == null ? "" : value.trim();
    }
}
