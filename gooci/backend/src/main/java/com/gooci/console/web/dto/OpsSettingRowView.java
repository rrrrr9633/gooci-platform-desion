package com.gooci.console.web.dto;

import com.gooci.console.service.PlatformSetting.Field;
import java.util.List;
import java.util.Map;

public record OpsSettingRowView(String paramKey, String paramName, Map<String, Integer> values,
                                Map<String, Integer> defaults, String description, boolean drifted,
                                List<Field> fields) {}
