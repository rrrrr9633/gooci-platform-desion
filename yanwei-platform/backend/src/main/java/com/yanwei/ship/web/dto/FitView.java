package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName FitView
 * @Description 齐套校验结果
 */
@Getter
@Setter
public class FitView {
    private boolean ok;
    private List<FitItemView> items = new ArrayList<>();
}
