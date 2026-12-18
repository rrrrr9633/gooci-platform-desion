package com.yanwei.platform.web.dto;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RoleView
 * @Description 身份角色
 */
@Getter
@Setter
public class RoleView {

    private Long id;
    private String code;
    private String name;
    private List<String> entries = new ArrayList<>();
    private boolean admin;
}
