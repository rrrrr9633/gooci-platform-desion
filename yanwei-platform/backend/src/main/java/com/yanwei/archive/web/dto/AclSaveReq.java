package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

@Getter
@Setter
public class AclSaveReq {
    private String store;
    private String currentRole;
    private Map<String, List<List<Integer>>> matrix;
}
