package com.yanwei.platform.web.dto;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ActorView
 * @Description 当前操作人或已跳入的谷器账号
 */
@Getter
@Setter
public class ActorView {

    private Long id;
    private String goociUid;
    private String name;
    private String title;
    private String mobile;
    private List<String> roles = new ArrayList<>();
    private List<String> entries = new ArrayList<>();
    private boolean admin;
    private String lastEntry;
}
