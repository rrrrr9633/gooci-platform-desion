package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * @ClassName DocView
 * @Description 图档对外字段
 */
@Getter
@Setter
public class DocView {
    private Long id;
    private String dwgNo;
    private String name;
    private String spec;
    private String material;
    private String version;
    private String status;
    private String secret;
    private String customer;
    private String category;
    private Integer orderCount;
    private String lastPrintAt;
    private Integer pageCount;
    private String standard;
    private String weight;
    private String process;
    private String customerScope;
    private String previewTitle;
    private List<Map<String, Object>> products = new ArrayList<>();
    private List<Map<String, Object>> versions = new ArrayList<>();
    private List<Map<String, Object>> logs = new ArrayList<>();
    private boolean recentUpload;
    private boolean recentPrint;
    private boolean pendingLink;
    private boolean noDwg;
}
