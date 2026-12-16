package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName OpsEnterRowView
 * @Description 运营台企业一行
 * @author GooCi
 * @date 2026-03-26
 */
@Getter
@Setter
public class OpsEnterRowView {

    private String id;

    private String enterCode;

    private String enterName;

    private String certStatus;

    private String regionText;

    private String industryName;

    private int appCount;

    private int visibleAppCount;

    private List<String> appNames = new ArrayList<>();

    private String expireDate;

    private Integer seatUsed;

    private Integer seatLimit;

    private BigDecimal storageUsedGb;

    private BigDecimal storageLimitGb;

    private String settleMode;

    private String salesOwner;

    private LocalDateTime lastLoginTime;

    private String holdFlag;

    private String holdReason;

    private String holdUntil;
}
