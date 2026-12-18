package com.gooci.console.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gooci.console.security.LoginUserHolder;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

/** Run directly with the test classpath. No Spring application, DataSource or HTTP server. */
public class ZhiguLaunchCheck {
    static final String HUB = "AI_HUB", Z = "AI_ZHIGU";
    static final String CLASSIC = "00000000-0000-4000-8000-000000000001";
    static final String NEW = "00000000-0000-4000-8000-000000000002";
    static final String COMPANY = "company", USER = "employee";
    static final String OLD_URL = "https://classic.example.test", NEW_URL = "https://zhigu.example.test";
    static final String FIRST = UUID.randomUUID().toString(), SECOND = UUID.randomUUID().toString();
    static final ObjectMapper JSON = new ObjectMapper();

    static final class Memory extends JdbcTemplate {
        boolean granted = true;
        String company = COMPANY;
        Map<Object,Object[]> tickets = new HashMap<>();
        @Override public int update(String sql, Object... args) {
            if (sql.startsWith("INSERT INTO TR_CLOUD_LAUNCH")) tickets.put(args[0], args);
            else if (sql.contains("WHERE CODE_HASH")) return tickets.remove(args[0]) == null ? 0 : 1;
            else if (!sql.contains("WHERE EXPIRES_AT")) throw new AssertionError(sql);
            return 1;
        }
        @Override public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
            if (!sql.contains("PUBLIC_ORIGIN")) throw new AssertionError(sql);
            return List.of();
        }
        @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            Object[] row;
            if (sql.contains("FROM TR_CLOUD_LAUNCH")) {
                var ticket = tickets.get(args[0]);
                if (ticket == null || !ticket[2].equals(args[1])) return List.of();
                row = new Object[] {ticket[1], ticket[3], ticket[4]};
            } else if (sql.contains("SELECT TS_ENTER_ID")) row = new Object[] { company };
            else if (sql.contains("u.ROLE_NAME")) row = new Object[] {USER, company, "employee"};
            else if (sql.contains("ai_effective")) row = new Object[] {"BOTH", granted, true};
            else if (sql.toUpperCase(Locale.ROOT).contains("TM_APP_OPEN"))
                row = new Object[] {"app", Z, "Zhigu", "/", "0", "0", "0", USER, 1, "1"};
            else throw new AssertionError(sql);
            var result = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{ResultSet.class},
                (proxy, method, a) -> {
                    int i = (int)a[0] - 1;
                    return switch (method.getName()) {
                        case "getString" -> String.valueOf(row[i]);
                        case "getBoolean" -> row[i] instanceof Boolean value ? value : i == 4 || i == 9;
                        case "getLong" -> (long)row[i];
                        case "getInt" -> 1;
                        default -> throw new AssertionError(method.getName());
                    };
                });
            try {
                T first = mapper.mapRow(result, 0);
                if (!sql.toUpperCase(Locale.ROOT).contains("TM_APP_OPEN")) return List.of(first);
                row[0] = "classic-app";
                row[1] = HUB;
                row[2] = "Classic";
                return List.of(first, mapper.mapRow(result, 1));
            } catch (SQLException ex) { throw new AssertionError(ex); }
        }
    }
    static String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
    static CloudLaunchService service(Memory db, boolean configured) throws Exception {
        var settings = new StandardEnvironment();
        var config = Map.<String,Object>of("GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL", "",
            "GOOCI_CLOUD_DEPLOYMENT_CREDENTIAL_HASHES", JSON.writeValueAsString(Map.of(CLASSIC,digest(FIRST),NEW,digest(SECOND))),
            "GOOCI_ZHIGU_DEPLOYMENTS", configured ? JSON.writeValueAsString(List.of(Map.of(
                "enterpriseId", COMPANY, "deploymentId", NEW, "publicOrigin", NEW_URL))) : "[]");
        settings.getPropertySources().addFirst(new MapPropertySource("synthetic", config));
        var registry = new CloudDeploymentRegistry(db, "", "cloud") {
            public Deployment find(String company) { return new Deployment(CLASSIC, OLD_URL); }
            String publicOrigin(String url) { return url; }
        };
        var access = new CloudModuleAccess(db,registry) {
            List<String> accountModules(String user, String id) {
                return CLASSIC.equals(id) && USER.equals(user) ? List.of(HUB, Z) : List.of();
            }
        };
        return new CloudLaunchService(db, registry, access, null, JSON, settings);
    }
    static void check(boolean condition) { if (!condition) throw new AssertionError(); }
    static void denied(int status, Runnable task) {
        try { task.run(); throw new AssertionError("Expected denial"); }
        catch (ResponseStatusException e) { check(e.getStatusCode().value() == status); }
    }
    public static void main(String[] args) throws Exception {
        var db = new Memory();
        var api = service(db,true);
        var legacy = service(db,false);
        LoginUserHolder.setUserId(USER);
        try {
            denied(503, () -> legacy.issue(Z));
            var classic = api.issue(HUB);
            var launch = api.issue(Z);
            check(OLD_URL.equals(classic.publicOrigin()) && NEW_URL.equals(launch.publicOrigin()));
            denied(403, () -> api.redeem(CLASSIC,FIRST,launch.code()));
            denied(403, () -> api.redeem(NEW,FIRST,launch.code()));
            check(api.redeem(CLASSIC,FIRST,classic.code()).modules().equals(List.of(HUB)));
            check(api.snapshot(CLASSIC,FIRST,USER).modules().equals(List.of(HUB)));
            db.granted = false;
            denied(403, () -> api.issue(Z));
            denied(403, () -> api.redeem(NEW,SECOND,launch.code()));
            denied(403, () -> api.snapshot(NEW,SECOND,USER));
            db.granted = true;
            db.company = "other";
            denied(503, () -> api.issue(Z));
            denied(403, () -> api.snapshot(NEW,SECOND,USER));
            db.company = COMPANY;
            var identity = api.redeem(NEW,SECOND,launch.code());
            check(identity.modules().equals(List.of(Z)) && identity.enterpriseId().equals(COMPANY));
            check(api.snapshot(NEW,SECOND,USER).deploymentId().equals(NEW));
            denied(403, () -> api.redeem(NEW,SECOND,launch.code()));
            check(db.tickets.isEmpty());
            System.out.println("Synthetic cloud launch checks passed");
        } finally { LoginUserHolder.clear(); }
    }
}
