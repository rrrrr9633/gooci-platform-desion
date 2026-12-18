package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @ClassName AclBoardView
 * @Description 权限密级整页
 */
@Getter
@Setter
public class AclBoardView {
    private String store;
    private String currentRole;
    private List<String> roles = new ArrayList<>();
    private Map<String, List<List<Integer>>> matrix = new LinkedHashMap<>();
    private List<GrantView> grants = new ArrayList<>();

    @Getter
    @Setter
    public static class GrantView {
        private Long id;
        private String title;
        private String userName;
        private String scope;
        private String tag;
        private String tagKind;
    }
}
