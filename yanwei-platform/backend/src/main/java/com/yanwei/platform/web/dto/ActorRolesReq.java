package com.yanwei.platform.web.dto;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ActorRolesReq
 * @Description 给跳进来的人配角色
 */
@Getter
@Setter
public class ActorRolesReq {

    private List<String> roleCodes = new ArrayList<>();
}
