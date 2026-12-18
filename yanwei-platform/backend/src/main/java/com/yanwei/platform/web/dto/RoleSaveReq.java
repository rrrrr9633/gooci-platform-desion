package com.yanwei.platform.web.dto;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RoleSaveReq
 * @Description 改角色能进的入口
 */
@Getter
@Setter
public class RoleSaveReq {

    private String name;
    private List<String> entries = new ArrayList<>();
}
