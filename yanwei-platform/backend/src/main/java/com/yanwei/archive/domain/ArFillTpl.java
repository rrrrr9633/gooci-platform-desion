package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArFillTpl
 * @Description 填参版本 TD_AR_FILL_TPL：挂在图档图纸上，原图 + 字母锚点
 */
@Getter
@Setter
@TableName("TD_AR_FILL_TPL")
public class ArFillTpl {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("DOC_ID")
    private Long docId;
    @TableField("VER_NO")
    private Integer verNo;
    @TableField("CURRENT_FLAG")
    private Integer currentFlag;
    @TableField("TPL_CODE")
    private String tplCode;
    @TableField("DWG_NO")
    private String dwgNo;
    @TableField("NAME")
    private String name;
    @TableField("MATERIAL")
    private String material;
    @TableField("STANDARD")
    private String standard;
    @TableField("IMAGE_KIND")
    private String imageKind;
    @TableField("IMAGE_BODY")
    private String imageBody;
    @TableField("ANCHORS_JSON")
    private String anchorsJson;
    @TableField("COLS_JSON")
    private String colsJson;
    @TableField("STATUS")
    private String status;
    @TableField("OPERATOR")
    private String operator;
    @TableField("UPDATED_AT")
    private String updatedAt;
}
