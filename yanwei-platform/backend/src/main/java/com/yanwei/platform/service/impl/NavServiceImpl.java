package com.yanwei.platform.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.platform.domain.NavGroup;
import com.yanwei.platform.domain.NavItem;
import com.yanwei.platform.identity.CurrentActor;
import com.yanwei.platform.mapper.NavGroupMapper;
import com.yanwei.platform.mapper.NavItemMapper;
import com.yanwei.platform.service.NavService;
import com.yanwei.platform.web.dto.NavGroupView;
import com.yanwei.platform.web.dto.NavItemView;
import com.yanwei.platform.web.dto.NavTreeView;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * @ClassName NavServiceImpl
 * @Description 按 SORT_NO 组装导航；落地页优先匹配菜单项 ENTRY_CODE，其次匹配分组 ENTRY_CODE 的第一项
 */
@Service
public class NavServiceImpl implements NavService {

    private final NavGroupMapper navGroupMapper;
    private final NavItemMapper navItemMapper;

    public NavServiceImpl(NavGroupMapper navGroupMapper, NavItemMapper navItemMapper) {
        this.navGroupMapper = navGroupMapper;
        this.navItemMapper = navItemMapper;
    }

    @Override
    public NavTreeView loadTree(String entryCode) {
        List<NavGroup> groups = navGroupMapper.selectList(
                new LambdaQueryWrapper<NavGroup>().orderByAsc(NavGroup::getSortNo));
        List<NavItem> items = navItemMapper.selectList(
                new LambdaQueryWrapper<NavItem>().orderByAsc(NavItem::getSortNo));
        Map<String, List<NavItem>> byGroup = items.stream()
                .collect(Collectors.groupingBy(NavItem::getGroupCode));

        CurrentActor.Snapshot actor = CurrentActor.get();
        NavTreeView tree = new NavTreeView();
        for (NavGroup group : groups) {
            List<NavItem> rows = visibleItems(group, byGroup.getOrDefault(group.getGroupCode(), List.of()), actor);
            if (rows.isEmpty()) continue;
            NavGroupView view = new NavGroupView();
            view.setCode(group.getGroupCode());
            view.setName(group.getGroupName());
            view.setEntryCode(group.getEntryCode());
            for (NavItem row : rows) {
                NavItemView item = new NavItemView();
                item.setCode(row.getItemCode());
                item.setName(row.getItemName());
                item.setPath(row.getPath());
                item.setEntryCode(row.getEntryCode());
                view.getItems().add(item);
            }
            tree.getGroups().add(view);
        }
        tree.setLandingCode(resolveLanding(entryCode, flatten(tree), groups));
        return tree;
    }

    private List<NavItem> visibleItems(NavGroup group, List<NavItem> rows, CurrentActor.Snapshot actor) {
        List<NavItem> out = new ArrayList<>();
        for (NavItem row : rows) {
            if (visible(group, row, actor)) out.add(row);
        }
        return out;
    }

    private boolean visible(NavGroup group, NavItem row, CurrentActor.Snapshot actor) {
        if ("actors".equals(row.getItemCode())) return actor.admin();
        if (actor.admin()) return true;
        if ("setup".equals(group.getGroupCode())) return actor.entries().contains("qc");
        if (group.getEntryCode() != null && actor.entries().contains(group.getEntryCode())) return true;
        return row.getEntryCode() != null && actor.entries().contains(row.getEntryCode());
    }

    private List<NavItem> flatten(NavTreeView tree) {
        List<NavItem> items = new ArrayList<>();
        for (NavGroupView group : tree.getGroups()) {
            for (NavItemView row : group.getItems()) {
                NavItem item = new NavItem();
                item.setItemCode(row.getCode());
                item.setEntryCode(row.getEntryCode());
                item.setGroupCode(group.getCode());
                items.add(item);
            }
        }
        return items;
    }

    private String resolveLanding(String entryCode, List<NavItem> items, List<NavGroup> groups) {
        if (entryCode != null && !entryCode.isBlank()) {
            String code = entryCode.trim();
            for (NavItem item : items) {
                if (code.equals(item.getEntryCode())) {
                    return item.getItemCode();
                }
            }
            for (NavGroup group : groups) {
                if (code.equals(group.getEntryCode())) {
                    for (NavItem item : items) {
                        if (group.getGroupCode().equals(item.getGroupCode())) {
                            return item.getItemCode();
                        }
                    }
                }
            }
        }
        return items.isEmpty() ? null : items.get(0).getItemCode();
    }
}
