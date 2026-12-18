package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName IdListReq
 * @Description 勾选 id 列表
 */
@Getter
@Setter
public class IdListReq {
    private List<Long> ids = new ArrayList<>();
}
