package com.gooci.console.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * @ClassName CreateOpsEnterCommand
 * @Description 运营台新建租户。同时开企业管理员账号，不走公开注册验证码
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class CreateOpsEnterCommand {

    @Size(max = 50, message = "租户编码过长")
    private String enterCode;

    @NotBlank(message = "租户名称不能为空")
    @Size(max = 100, message = "租户名称过长")
    private String enterName;

    @Size(max = 100, message = "行业过长")
    private String industryName;

    @Size(max = 50, message = "省过长")
    private String provinceName;

    @Size(max = 50, message = "市过长")
    private String cityName;

    @Size(max = 50, message = "区过长")
    private String districtName;

    @Size(max = 300, message = "地址过长")
    private String addressText;

    @Size(max = 100, message = "联系人过长")
    private String contactName;

    @NotBlank(message = "管理员手机不能为空")
    @Size(max = 20, message = "手机号过长")
    private String adminMobile;

    @NotBlank(message = "管理员姓名不能为空")
    @Size(max = 100, message = "管理员姓名过长")
    private String adminName;

    @NotBlank(message = "初始密码不能为空")
    @Size(min = 6, max = 64, message = "密码至少6位")
    private String loginPassword;

    @Size(max = 20, message = "到期日过长")
    private String expireDate;

    private Integer seatUsed;

    private Integer seatLimit;

    private BigDecimal storageUsedGb;

    private BigDecimal storageLimitGb;

    @Size(max = 50, message = "结算方式过长")
    private String settleMode;

    @Size(max = 50, message = "责任销售过长")
    private String salesOwner;
}
