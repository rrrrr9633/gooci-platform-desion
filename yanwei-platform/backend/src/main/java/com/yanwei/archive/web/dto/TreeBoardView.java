package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName TreeBoardView
 * @Description 树 + 快捷视图
 */
@Getter
@Setter
public class TreeBoardView {
    private List<TreeNodeView> nodes = new ArrayList<>();
    private List<TreeNodeView> quick = new ArrayList<>();
}
