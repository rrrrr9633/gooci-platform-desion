package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArchiveDoc
 * @Description 图档主档 TD_AR_DOC
 */
@Getter
@Setter
@TableName("TD_AR_DOC")
public class ArchiveDoc {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("DWG_NO")
    private String dwgNo;
    @TableField("NAME")
    private String name;
    @TableField("SPEC")
    private String spec;
    @TableField("MATERIAL")
    private String material;
    @TableField("VERSION")
    private String version;
    @TableField("STATUS")
    private String status;
    @TableField("SECRET")
    private String secret;
    @TableField("CUSTOMER")
    private String customer;
    @TableField("CATEGORY")
    private String category;
    @TableField("ORDER_COUNT")
    private Integer orderCount;
    @TableField("LAST_PRINT_AT")
    private String lastPrintAt;
    @TableField("PAGE_COUNT")
    private Integer pageCount;
    @TableField("STANDARD")
    private String standard;
    @TableField("WEIGHT")
    private String weight;
    @TableField("PROCESS")
    private String process;
    @TableField("CUSTOMER_SCOPE")
    private String customerScope;
    @TableField("PREVIEW_TITLE")
    private String previewTitle;
    @TableField("PRODUCTS_JSON")
    private String productsJson;
    @TableField("VERSIONS_JSON")
    private String versionsJson;
    @TableField("LOGS_JSON")
    private String logsJson;
    @TableField("RECENT_UPLOAD")
    private Integer recentUpload;
    @TableField("RECENT_PRINT")
    private Integer recentPrint;
    @TableField("PENDING_LINK")
    private Integer pendingLink;
    @TableField("NO_DWG")
    private Integer noDwg;
}
