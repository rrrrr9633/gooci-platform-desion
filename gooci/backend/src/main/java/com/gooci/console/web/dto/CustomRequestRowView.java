package com.gooci.console.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName CustomRequestRowView
 * @Description 定制需求清单一行
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
public class CustomRequestRowView {

    private String reqNo;

    private String enterName;

    private String content;

    private String askedDate;

    private int askCount;

    private String statusFlag;

    private String statusText;
}
