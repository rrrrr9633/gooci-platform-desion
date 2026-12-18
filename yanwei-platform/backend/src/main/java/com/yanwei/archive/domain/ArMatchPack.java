package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArMatchPack
 * @Description 多图号产品主图号 TD_AR_MATCH_PACK
 */
@Getter
@Setter
@TableName("TD_AR_MATCH_PACK")
public class ArMatchPack {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("MAIN_NO")
    private String mainNo;
    @TableField("NOTE")
    private String note;
}
