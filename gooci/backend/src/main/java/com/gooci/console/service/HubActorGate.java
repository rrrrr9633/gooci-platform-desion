package com.gooci.console.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gooci.console.common.AiFamily;
import com.gooci.console.domain.SysUser;
import com.gooci.console.mapper.SysUserMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 企业账号点进 AI 中台时，把这个人的延伟短票写到客户工作区。
 * 中台工具层没有工作台 Bearer，凭这份票打延伟总线。
 */
@Service
public class HubActorGate {

    private final SysUserMapper users;
    private final ModuleHandoffService handoff;
    private final ObjectMapper mapper;
    private final Path hubHome;

    public HubActorGate(
            SysUserMapper users,
            ModuleHandoffService handoff,
            ObjectMapper mapper,
            @Value("${gooci.ai-hub-home}") String hubHome) {
        this.users = users;
        this.handoff = handoff;
        this.mapper = mapper;
        this.hubHome = Path.of(hubHome.trim());
    }

    public void plant(String userId, String appCode) {
        if (userId == null || userId.isBlank()) return;
        if (!AiFamily.HUB.equals(appCode) && !AiFamily.member(appCode)) return;
        String token = handoff.ticketForUser(userId, "AI_HUB");
        if (token == null || token.isBlank()) return;
        SysUser user = users.selectById(userId);
        try {
            Map<String, String> actor = new LinkedHashMap<>();
            actor.put("uid", userId);
            actor.put("name", user == null || user.getDisplayName() == null ? "未命名" : user.getDisplayName());
            actor.put("enterId", user == null || user.getTsEnterId() == null ? "" : user.getTsEnterId());
            String actorJson = mapper.writeValueAsString(actor);
            plantDir(hubHome.resolve(".dsh"), token, actorJson);
            Path workspace = hubHome.resolve("default-workspace");
            if (Files.isDirectory(workspace)) {
                plantDir(workspace.resolve(".dsh"), token, actorJson);
            }
        } catch (Exception ignored) {
            /* 写不进客户工作区时，延伟无票仍走演示人 */
        }
    }

    public String token() {
        for (Path file : List.of(
                hubHome.resolve("default-workspace/.dsh/yanwei-handoff"),
                hubHome.resolve(".dsh/yanwei-handoff"))) {
            try {
                if (Files.isRegularFile(file)) {
                    return Files.readString(file, StandardCharsets.UTF_8).trim();
                }
            } catch (Exception ignored) {
                /* 下一份 */
            }
        }
        return "";
    }

    private static void plantDir(Path dir, String token, String actorJson) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("yanwei-handoff"), token, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("yanwei-actor.json"), actorJson, StandardCharsets.UTF_8);
    }
}
