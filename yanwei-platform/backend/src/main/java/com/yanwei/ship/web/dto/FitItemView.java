package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName FitItemView
 * @Description 齐套校验单项
 */
@Getter
@Setter
public class FitItemView {
    private String name;
    private boolean ok;
    private String detail;
}
