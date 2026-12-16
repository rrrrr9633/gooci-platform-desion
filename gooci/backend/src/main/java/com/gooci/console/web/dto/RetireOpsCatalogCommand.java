package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RetireOpsCatalogCommand
 * @Description 废弃应用中心条目。目录软删，所有租户已开通记录同步下架
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class RetireOpsCatalogCommand {

    @NotBlank(message = "请选择应用")
    private String appCode;
}
