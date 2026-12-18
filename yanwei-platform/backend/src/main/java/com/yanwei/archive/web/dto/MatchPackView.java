package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @ClassName MatchPackView
 * @Description 主图号带出的分图组
 */
@Getter
@Setter
public class MatchPackView {
    private String mainNo;
    private String note;
    private List<MatchPackItemView> items;
}
